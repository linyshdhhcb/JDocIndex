"""Generate bounded container fixtures; optionally check OFDRW helloworld.ofd."""
from pathlib import Path
import sys
import tempfile
from zipfile import ZipFile
from email.message import EmailMessage
from worker import bundle
from check_tables import extract


def fixtures(root):
    msg = EmailMessage()
    msg.set_content("Pump pressure 002.75 bar.")
    msg.add_attachment(b"omitted", maintype="application", subtype="octet-stream")
    (root / "sample.eml").write_bytes(msg.as_bytes())
    with ZipFile(root / "sample.zip", "w") as z:
        z.writestr("notes/test.txt", "Pump pressure 002.75 bar.")
    with ZipFile(root / "sample.epub", "w") as z:
        z.writestr("mimetype", "application/epub+zip")
        z.writestr("META-INF/container.xml", '<container><rootfiles><rootfile full-path="OPS/content.opf"/></rootfiles></container>')
        z.writestr("OPS/content.opf", '<package><manifest><item id="a" href="a.xhtml"/><item id="b" href="b.xhtml"/></manifest>'
                   '<spine><itemref idref="b"/><itemref idref="a"/></spine></package>')
        z.writestr("OPS/a.xhtml", "<html><body>Afterword</body></html>")
        z.writestr("OPS/b.xhtml", "<html><body>Pump pressure 002.<em>75</em> bar.<script>hidden</script>tail1<style>hidden</style>tail2</body></html>")
    with ZipFile(root / "sample.wps", "w") as z:
        z.writestr("word/document.xml", "<document><body><p><r><t>Pump pressure 002.</t></r><del><r><t>hidden</t></r></del><hyperlink><r><t>75</t></r></hyperlink><r><t> bar.</t></r></p></body></document>")
    with ZipFile(root / "sample.ofd", "w") as z:
        z.writestr("OFD.xml", "<OFD><DocBody><DocRoot>Doc/Document.xml</DocRoot></DocBody></OFD>")
        z.writestr("Doc/Document.xml", '<Document><Pages><Page BaseLoc="p.xml"/></Pages></Document>')
        z.writestr("Doc/p.xml", "<Page><TextCode>Pump pressure 002.75 bar.</TextCode></Page>")


if __name__ == "__main__":
    if not __debug__:
        raise ValueError("Assertions required")
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        fixtures(root)
        files = list(root.glob("sample.*"))
        if len(sys.argv) > 2:
            files.append(Path(sys.argv[2]))
        for source in files:
            report, chunks, text = extract(source)
            assert report["conclusion"] == "REVIEW_REQUIRED", report["conclusion"]
            value = "OFD Reader" if source.stem in ("hello", "helloworld") else "002.75"
            assert "omitted" not in text
            assert any(value in c["text"] and c["sourceRanges"] for c in chunks)
            if source.suffix in (".epub", ".wps"):
                assert "hidden" not in text
            if source.suffix == ".epub":
                assert "tail1tail2" in text
                assert text.index(value) < text.index("Afterword")
            print(source.name, "passed", flush=True)
        for entry in ("../invalid.txt", "/abs.txt", "nested.zip", "a\\b.txt"):
            source = root / "unsafe.zip"
            with ZipFile(source, "w") as z:
                z.writestr(entry.replace("\\", "/"), "blocked")
            if "\\" in entry:
                source.write_bytes(source.read_bytes().replace(b"a/b.txt", b"a\\b.txt"))
            try:
                bundle(source, 0)
            except ValueError:
                continue
            raise AssertionError(entry)
