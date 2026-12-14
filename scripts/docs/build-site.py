"""Compile the tracked Markdown tree. Run after installing scripts/docs/requirements.txt."""
import html
import json
import os
from pathlib import Path
import posixpath
import shutil
import subprocess
from urllib.parse import urlsplit
from xml.etree import ElementTree

from bs4 import BeautifulSoup
import markdown
import re

root = Path(__file__).resolve().parents[2]
os.chdir(root)
out = root / ".build/site"
files = set(subprocess.check_output(["git", "ls-files"], text=True, encoding="utf8").splitlines())
pages = sorted(f for f in files if f.endswith(".md") and not f.startswith("."))
version = ElementTree.parse("pom.xml").findtext("{*}version")
index = []
style = """
:root{color-scheme:light dark;--paper:#f8fafb;--ink:#19283a;--accent:#00665e;--edge:#d5dfe4}
@media(prefers-color-scheme:dark){:root{--paper:#101922;--ink:#e0edf1;--accent:#63decd;--edge:#3b4957}}
body{background:var(--paper);color:var(--ink);font:17px/1.75 system-ui;margin:auto;max-width:64rem;padding:2vw 5vw}
nav{display:flex;flex-wrap:wrap;align-items:center;gap:1rem;border-bottom:1px solid var(--edge);padding:1rem 0}
a{color:var(--accent);text-underline-offset:.22em}h1,h2,h3{line-height:1.3;margin-top:1.8em}
img{max-width:100%}pre,table{display:block;overflow:auto;border-collapse:collapse}
th,td,pre,input{border:1px solid var(--edge);padding:.6rem}input{font:inherit;border-radius:.4rem}
code{overflow-wrap:anywhere}pre{border-left:4px solid var(--accent)}
"""
script = """
const field=document.querySelector('input'), results=document.getElementById('results');
field.addEventListener('input',()=>{
  results.replaceChildren();
  const q=field.value.trim().toLowerCase();
  if(!q)return;
  for(const [file,title,body] of docs.filter(d=>d[2].includes(q)).slice(0,12)){
    const link=document.createElement('a');
    link.href=document.body.dataset.base+file;
    link.textContent=title+' · '+file;
    results.append(link,document.createElement('br'));
  }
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
    title = (soup.h1.get_text(strip=True) if soup.h1 else "") or name
    for tag in soup.select("a[href],img[src]"):
        attr = "src" if tag.name == "img" else "href"
        url = urlsplit(tag[attr])
        if not url.path and url.fragment and not url.netloc and not url.scheme and not soup.find(id=url.fragment):
            raise ValueError((name, url.fragment))
        if url.scheme or url.netloc or not url.path:
            continue
        local = posixpath.normpath(str(path.parent.as_posix()) + "/" + url.path)
        if local in pages:
            tag[attr] = base + target(local) + ("#" + url.fragment if url.fragment else "")
        elif local in files and attr == "src":
            (out / local).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(local, out / local)
            tag[attr] = base + local
        else:
            tag[attr] = "https://github.com/linyshdhhcb/JDocIndex/blob/main/" + local
    index.append([target(name), title, soup.get_text(" ", strip=True).lower()])
    lang = "en" if name == "README.en.md" else "zh"
    dest.write_text(f"""<!doctype html><html lang="{lang}"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{html.escape(title)} · JDocIndex</title><style>{style}</style>
<body data-base="{base}"><nav><strong>JDocIndex {version}</strong>
<a href="{base}index.html">中文</a><a href="{base}README.en.html">English</a>
<a href="{base}docs/README.html">文档 / Docs</a>
<input type="search" aria-label="搜索 / Search" placeholder="搜索 / Search"></nav>
<div id="results" aria-live="polite"></div><main>{soup}</main>
<script src="{base}search.js"></script></body></html>""", encoding="utf8")
(out / "search.js").write_text("const docs=" + json.dumps(index, ensure_ascii=False) + ";" + script, encoding="utf8")
for page, _, _ in index:
    p = out / page
    for node in BeautifulSoup(p.read_bytes(), "html.parser", from_encoding="utf8").select("a[href],img[src],script[src]"):
        url = urlsplit(node.get("href", node.get("src")))
        if not url.scheme and not url.netloc and url.path and not (p.parent / url.path).is_file():
            raise ValueError((page, url.path))
print(len(index), "pages checked", version)
