"""Compile the tracked Markdown tree. Run after installing scripts/docs/requirements.txt."""
import html
import json
import os
from pathlib import Path
import posixpath
import re
import shutil
import subprocess
from urllib.parse import unquote, urlsplit
from xml.etree import ElementTree

from bs4 import BeautifulSoup
import markdown

root = Path(__file__).resolve().parents[2]
os.chdir(root)
out = root / ".build/site"
files = set(subprocess.check_output(["git", "ls-files"], text=True, encoding="utf8").splitlines())
pages = sorted(f for f in files if f.endswith(".md") and not f.startswith("."))
version = ElementTree.parse("pom.xml").findtext("{*}version")
index = []
anchors = {}
folders = {d.as_posix() for f in files for d in Path(f).parents}
for section in ("README", "docs/README", "docs/quickstart", "docs/deployment"):
    blocks = [re.findall(r"^```.*?^```", Path(section + ext).read_text("utf8"), re.M | re.S)
              for ext in (".md", ".en.md")]
    if blocks[0] != blocks[1]:
        raise ValueError(f"Code examples differ between translations: {section}")

style = """
:root{color-scheme:light dark;--paper:#f8fafb;--ink:#19283a;--accent:#00665e;--edge:#d5dfe4}
@media(prefers-color-scheme:dark){:root{--paper:#101922;--ink:#e0edf1;--accent:#63decd;--edge:#3b4957}}
body{background:var(--paper);color:var(--ink);font:17px/1.75 system-ui;margin:auto;max-width:80rem;padding:0 4vw 5rem;overflow-wrap:anywhere}
header{display:flex;flex-wrap:wrap;align-items:center;gap:1rem;border-bottom:1px solid var(--edge);padding:1rem 0}
a{color:var(--accent);text-underline-offset:.22em}h1,h2,h3{line-height:1.3;margin-top:1.8em}
img{max-width:100%}pre,table{display:block;overflow:auto;border-collapse:collapse}
th,td,pre,input{border:1px solid var(--edge);padding:.6rem}input{font:inherit;border-radius:.4rem}
pre{border-left:4px solid var(--accent);font-size:.9em;padding:1rem}
header a:first-child{font-weight:750;text-decoration:none;color:var(--ink)}
header input{margin-left:auto;background:var(--paper);color:var(--ink);min-width:0}
main{min-width:0;max-width:57rem;margin:auto;width:100%}
h1{font-size:clamp(1.6rem,4vw,2.3rem);margin:1em 0}
h2{font-size:1.45rem;border-bottom:1px solid var(--edge);padding-bottom:.4em}
h2,h3{scroll-margin-top:1em}
th{text-align:left}td,th{vertical-align:top}
code{font-size:.94em}pre code{font-size:inherit}
article{display:grid;grid-template-columns:minmax(0,1fr) 14rem;gap:4vw}
aside{position:sticky;top:2rem;align-self:start;max-height:85vh;overflow:auto;
  padding-left:1.25rem;border-left:1px solid var(--edge);margin-top:2.6rem;font-size:.9rem}
aside a,#results a{display:block;text-decoration:none;padding:.3em 0}
aside a:hover,#results a:hover{text-decoration:underline}
#results:not(:empty){padding:1rem;border-bottom:1px solid var(--edge)}
#results small{margin-left:.75em;color:var(--ink)}
@media(max-width:58rem){
  article{display:block}aside{display:none}header{gap:.8rem;font-size:.95rem}
  header input{flex:1 1 100%}body{font-size:16px}table{font-size:.94em}
}
@media(max-width:39rem){
  header{display:grid;grid-template-columns:repeat(3,auto);justify-content:space-between}
  header a:first-child{grid-column:1/3}
  header a:last-of-type{grid-column:3;grid-row:1;justify-self:end}
  header input{grid-column:1/-1;width:100%;box-sizing:border-box}
  .routes tbody,.routes tr,.routes td{display:block}
  .routes thead{position:absolute;clip-path:inset(50%);height:1px;overflow:hidden}
  .routes tr{border-bottom:1px solid var(--edge);padding:.75rem 0}
  .routes td{border:none;padding:.12rem 0}
  .routes td:first-child{font-weight:650}
}
"""
script = """
const field=document.querySelector('input'), results=document.getElementById('results');
field.addEventListener('input',()=>{
  results.replaceChildren();
  const q=field.value.trim().toLowerCase();
  if(!q)return;
  const en=document.documentElement.lang==='en';
  const ranked=[];
  for(const [file,title,body,sections] of docs){
    if(!body.includes(q) && !title.toLowerCase().includes(q))continue;
    const heading=sections.find(([label])=>label.toLowerCase().includes(q));
    const archive=file.startsWith('docs/development/') || file==='docs/ISSUES.html';
    const score=(title.toLowerCase().includes(q)?8:heading?4:0)
      +(en===file.endsWith('.en.html')?2:0)-(archive?3:0);
    ranked.push({file,title,heading,score});
  }
  if(!ranked.length)results.textContent=en?'No matching pages':'没有找到相关页面';
  for(const {file,title,heading} of ranked.sort((a,b)=>b.score-a.score).slice(0,12)){
    const link=document.createElement('a'), path=document.createElement('small');
    link.href=document.body.dataset.base+file+(heading?'#'+heading[1]:'');
    link.textContent=title+(heading?' · '+heading[0]:'');
    path.textContent=file;
    link.append(path);
    results.append(link);
  }
});
field.addEventListener('keydown',event=>{
  if(event.key==='Escape'){field.value='';results.replaceChildren();}
});
"""


def slugify_unicode(value, separator):
    # Keep Unicode letters and repeated spaces left after punctuation removal.
    return re.sub(r"[^\w -]", "", value.lower()).replace(" ", separator)


def target(name):
    return "index.html" if name == "README.md" else name[:-3] + ".html"


for name in pages:
    path = Path(name)
    dest = out / target(name)
    dest.parent.mkdir(exist_ok=True, parents=True)
    base = "../" * (len(path.parts) - 1)
    source = path.read_text("utf8").replace('<div align="center">', '<div align="center" markdown="1">')
    rendered = markdown.markdown(source, extensions=["fenced_code", "tables", "toc", "md_in_html"],
                                 extension_configs={"toc": {"slugify": slugify_unicode}})
    soup = BeautifulSoup(rendered, "html.parser")
    title = soup.h1.get_text(strip=True) if soup.h1 else ""
    title = title or (soup.h1.img.get("alt") if soup.h1 and soup.h1.img else name)
    if name in {"docs/README.md", "docs/README.en.md", "docs/deployment.md", "docs/deployment.en.md"}:
        if soup.table:
            soup.table["class"] = ["routes"]
    anchors[target(name)] = {tag["id"] for tag in soup.select("[id]")}
    sections = [(h.get_text(" ", strip=True), h["id"]) for h in soup.select("h2[id], h3[id]")]
    headings = "".join(f'<a href="#{html.escape(h["id"])}">{html.escape(h.get_text(" ", strip=True))}</a>'
                       for h in soup.select("h2[id]"))
    for tag in soup.select("a[href],img[src]"):
        attr = "src" if tag.name == "img" else "href"
        url = urlsplit(tag[attr])
        if url.scheme or url.netloc or not url.path:
            continue
        local = posixpath.normpath(str(path.parent.as_posix()) + "/" + url.path)
        if local in folders and local + "/README.md" in pages:
            local += "/README.md"
        if local in pages:
            tag[attr] = base + target(local) + ("#" + url.fragment if url.fragment else "")
        elif local in files and attr == "src":
            (out / local).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(local, out / local)
            tag[attr] = base + local
        elif local in files or local in folders:
            kind = "tree" if local in folders else "blob"
            fragment = "#" + url.fragment if url.fragment else ""
            tag[attr] = f"https://github.com/linyshdhhcb/JDocIndex/{kind}/main/{local}{fragment}"
        else:
            raise ValueError(f"{name}: unknown target {tag[attr]}")
    index.append([target(name), title, soup.get_text(" ", strip=True).lower(), sections])
    en = name.endswith(".en.md")
    lang = "en" if en else "zh"
    suffix = ".en" if en else ""
    other = name[:-6] + ".md" if en else name[:-3] + ".en.md"
    switch = target(other) if other in pages else "docs/README.en.html"
    label = "Search docs" if en else "搜索文档"
    toc = "On this page" if en else "本页目录"
    content = f"<main>{soup}</main>"
    if headings:
        content = f"<article>{content}<aside><strong>{toc}</strong>{headings}</aside></article>"
    dest.write_text(f"""<!doctype html><html lang="{lang}"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{html.escape(title)} · JDocIndex</title><style>{style}</style>
<body data-base="{base}"><header>
<a href="{base}{'README.en.html' if en else 'index.html'}">JDocIndex {version}</a>
<a href="{base}docs/README{suffix}.html">{'Docs' if en else '文档'}</a>
<a href="{base}docs/quickstart{suffix}.html">{'Quickstart' if en else '快速入门'}</a>
<a href="{base}docs/deployment{suffix}.html">{'Deployment' if en else '独立部署'}</a>
<a href="{base}{switch}">{'中文' if en else 'English'}</a>
<input type="search" aria-label="{label}" placeholder="{label}"></header>
<div id="results" aria-live="polite"></div>{content}
<script src="{base}search.js"></script></body></html>""", encoding="utf8")
(out / "search.js").write_text("const docs=" + json.dumps(index, ensure_ascii=False) + ";" + script, encoding="utf8")
for page in anchors:
    p = out / page
    for node in BeautifulSoup(p.read_bytes(), "html.parser", from_encoding="utf8").select("a[href],img[src],script[src]"):
        url = urlsplit(node.get("href", node.get("src")))
        if url.scheme or url.netloc:
            continue
        local = posixpath.normpath(posixpath.join(posixpath.dirname(page), url.path)) if url.path else page
        if local not in anchors and local != "search.js" and local not in files:
            raise ValueError((page, url.path))
        if not (out / local).is_file():
            raise ValueError((page, url.path))
        if url.fragment and local in anchors and unquote(url.fragment) not in anchors[local]:
            raise ValueError(f"{page}: missing heading {local}#{url.fragment}")
print(len(index), "pages checked", version)
