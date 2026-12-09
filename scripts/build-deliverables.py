"""Create an allowlisted, credential-free document and screenshot handoff."""
from pathlib import Path
import html
import json
import re
import shutil
import zipfile
from docx import Document
from docx.shared import Inches, Pt, RGBColor
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.enum.table import WD_TABLE_ALIGNMENT, WD_CELL_VERTICAL_ALIGNMENT
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
DOCS = ROOT / "docs"
OUT = ROOT / "交付材料"
SOURCES = ["项目总结报告", "演示流程", "实验报告", "界面截图说明"]
PRESET = {
    "name": "compact_reference_guide", "header": "memo_masthead",
    "page": "Letter portrait,1in margins,header/footer0.492in,9360DXA content",
    "body": "Calibri11pt,Chinese宋体,before0/after6pt,line1.25",
    "headings": [(16,18,10,"2E74B5"),(13,14,7,"2E74B5"),(12,10,5,"1F4D78")],
    "table": "9360DXA,indent120DXA,cell margins80/80/120/120,fillE8EEF5",
    "named_overrides": {"title":"24pt black before0/after12", "CJK":"微软雅黑标题",
        "table_text":"9.5pt line1.15 before0/after4", "figure":"max6.4in wide/5.8in high"},
}


def fonts(style, size, color="222222", bold=False):
    style.font.name = "Calibri"
    style.font.size = Pt(size)
    style.font.color.rgb = RGBColor.from_string(color)
    style.font.bold = bold
    style.element.get_or_add_rPr().rFonts.set(qn("w:eastAsia"), "微软雅黑" if bold else "宋体")


def numbering(doc):
    root = doc.part.numbering_part.element
    aid = max([int(x.get(qn("w:abstractNumId"))) for x in root.findall(qn("w:abstractNum"))] + [0]) + 1
    result = {}
    for key, fmt, marker in [("bullet","bullet","•"),("decimal","decimal","%1.")]:
        abstract = OxmlElement("w:abstractNum"); abstract.set(qn("w:abstractNumId"),str(aid))
        lvl = OxmlElement("w:lvl"); lvl.set(qn("w:ilvl"),"0")
        for tag,value in [("start","1"),("numFmt",fmt),("lvlText",marker),("lvlJc","left")]:
            x=OxmlElement("w:"+tag);x.set(qn("w:val"),value);lvl.append(x)
        ppr=OxmlElement("w:pPr");tabs=OxmlElement("w:tabs");tab=OxmlElement("w:tab")
        tab.set(qn("w:val"),"num");tab.set(qn("w:pos"),"540");tabs.append(tab);ppr.append(tabs)
        ind=OxmlElement("w:ind");ind.set(qn("w:left"),"540");ind.set(qn("w:hanging"),"271");ppr.append(ind)
        lvl.append(ppr);abstract.append(lvl);root.append(abstract)
        nid=max([int(x.get(qn("w:numId"))) for x in root.findall(qn("w:num"))]+[0])+1
        num=OxmlElement("w:num");num.set(qn("w:numId"),str(nid))
        ref=OxmlElement("w:abstractNumId");ref.set(qn("w:val"),str(aid));num.append(ref);root.append(num)
        result[key]=nid;aid+=1
    return result


def setup(title):
    doc=Document();sec=doc.sections[0]
    sec.page_width=Inches(8.5);sec.page_height=Inches(11)
    sec.top_margin=sec.bottom_margin=sec.left_margin=sec.right_margin=Inches(1)
    sec.header_distance=sec.footer_distance=Inches(.492)
    fonts(doc.styles["Normal"],11)
    pf=doc.styles["Normal"].paragraph_format
    pf.space_before=Pt(0);pf.space_after=Pt(6);pf.line_spacing=1.25
    for i,(size,before,after,color) in enumerate(PRESET["headings"],1):
        st=doc.styles[f"Heading {i}"];fonts(st,size,color,True)
        st.paragraph_format.space_before=Pt(before);st.paragraph_format.space_after=Pt(after)
        st.paragraph_format.line_spacing=1.25;st.paragraph_format.keep_with_next=True
    for name,size,color,bold,before,after in [
        ("Title",24,"111111",True,0,12),("Subtitle",11,"555555",False,0,10),
        ("List Bullet",11,"222222",False,0,4),("List Number",11,"222222",False,0,4),
        ("Caption",9,"555555",False,4,4)]:
        st=doc.styles[name];fonts(st,size,color,bold)
        st.paragraph_format.space_before=Pt(before);st.paragraph_format.space_after=Pt(after)
        st.paragraph_format.line_spacing=1.15 if name=="Caption" else 1.25
    sec.header.paragraphs[0].text="简信 / 网络系统实践 / "+title
    sec.header.paragraphs[0].style="Caption"
    foot=sec.footer.paragraphs[0];foot.style="Caption";foot.alignment=WD_ALIGN_PARAGRAPH.RIGHT
    foot.add_run("第 ");field=OxmlElement("w:fldSimple");field.set(qn("w:instr"),"PAGE");foot._p.append(field);foot.add_run(" 页")
    doc.core_properties.author="网络系统实践项目";doc.core_properties.title=title
    doc.core_properties.subject="邮件系统课程交付材料"
    return doc,numbering(doc)


def inline(paragraph,text):
    for item in re.split(r"(\*\*.*?\*\*|\[[^\]]+\]\([^)]+\))",text):
        if item.startswith("**") and item.endswith("**"):paragraph.add_run(item[2:-2]).bold=True
        elif re.match(r"\[[^\]]+\]\([^)]+\)",item):
            label,target=re.match(r"\[([^\]]+)\]\(([^)]+)\)",item).groups()
            paragraph.add_run(label+"（"+target+"）")
        else:paragraph.add_run(item)


def table(doc,rows):
    count=len(rows[0]);widths={2:[2400,6960],3:[2400,2700,4260],4:[1300,1700,3300,3060],
        5:[1000,2900,1060,2200,2200]}.get(count,[9360//count]*count)
    widths[-1]+=9360-sum(widths)
    t=doc.add_table(rows=len(rows),cols=count);t.alignment=WD_TABLE_ALIGNMENT.LEFT;t.autofit=False
    pr=t._tbl.tblPr
    for tag,value in [("tblW",9360),("tblInd",120)]:
        node=pr.find(qn("w:"+tag))
        if node is None:node=OxmlElement("w:"+tag);pr.append(node)
        node.set(qn("w:w"),str(value));node.set(qn("w:type"),"dxa")
    borders=OxmlElement("w:tblBorders")
    for edge in ["top","left","bottom","right","insideH","insideV"]:
        b=OxmlElement("w:"+edge)
        for key,val in [("val","single"),("sz","4"),("color","D8DFE5")]:b.set(qn("w:"+key),val)
        borders.append(b)
    pr.append(borders);grid=t._tbl.tblGrid
    for child in list(grid):grid.remove(child)
    for width in widths:
        g=OxmlElement("w:gridCol");g.set(qn("w:w"),str(width));grid.append(g)
    for i,row in enumerate(t.rows):
        if i==0:row._tr.get_or_add_trPr().append(OxmlElement("w:tblHeader"))
        row._tr.get_or_add_trPr().append(OxmlElement("w:cantSplit"))
        for j,cell in enumerate(row.cells):
            cell.vertical_alignment=WD_CELL_VERTICAL_ALIGNMENT.CENTER
            w=cell._tc.get_or_add_tcPr().find(qn("w:tcW"));w.set(qn("w:w"),str(widths[j]));w.set(qn("w:type"),"dxa")
            mar=OxmlElement("w:tcMar")
            for edge,value in [("top",80),("bottom",80),("start",120),("end",120)]:
                x=OxmlElement("w:"+edge);x.set(qn("w:w"),str(value));x.set(qn("w:type"),"dxa");mar.append(x)
            cell._tc.get_or_add_tcPr().append(mar)
            p=cell.paragraphs[0];inline(p,rows[i][j])
            p.paragraph_format.space_before=Pt(0);p.paragraph_format.space_after=Pt(4);p.paragraph_format.line_spacing=1.15
            if count==5 and j in [0,2,3,4]:p.alignment=WD_ALIGN_PARAGRAPH.CENTER
            for r in p.runs:r.font.size=Pt(9.5);r.bold=(i==0)
            if i==0:
                shade=OxmlElement("w:shd");shade.set(qn("w:fill"),"E8EEF5");cell._tc.get_or_add_tcPr().append(shade)
    doc.add_paragraph().paragraph_format.space_after=Pt(4)


def picture(doc,path,caption):
    with Image.open(path) as image:w,h=image.size
    p=doc.add_paragraph();p.alignment=WD_ALIGN_PARAGRAPH.CENTER
    shape=p.add_run().add_picture(str(path),width=Inches(min(6.4,5.8*w/h)))
    shape._inline.docPr.set("descr",caption);p.paragraph_format.space_after=Pt(4)
    cap=doc.add_paragraph(caption,style="Caption");cap.alignment=WD_ALIGN_PARAGRAPH.CENTER


def export(name):
    doc,nums=setup(name);lines=(DOCS/(name+".md")).read_text(encoding="utf-8").splitlines();i=0
    while i<len(lines):
        line=lines[i].strip()
        if not line:i+=1;continue
        if line.startswith("|"):
            rows=[]
            while i<len(lines) and lines[i].strip().startswith("|"):
                cells=[x.strip() for x in lines[i].strip().strip("|").split("|")]
                if not all(re.match(r"^:?-+:?$",x) for x in cells):rows.append(cells)
                i+=1
            table(doc,rows);continue
        if line.startswith("!["):
            alt,link=re.match(r"!\[([^]]*)\]\(([^)]+)\)",line).groups();picture(doc,DOCS/link,alt)
        elif line.startswith("# "):
            doc.add_paragraph(line[2:],style="Title")
            doc.add_paragraph("简信邮件系统 · 课程交付材料 · 2026-11-22",style="Subtitle")
        elif line.startswith("## "):
            p=doc.add_heading(line[3:],level=1)
            if name=="界面截图说明" and (line.startswith("## 图") or line=="## 原始图片与使用建议"):
                p.paragraph_format.page_break_before=True
        elif re.match(r"^(\d+\. |- )",line):
            ordered=bool(re.match(r"^\d+\. ",line));p=doc.add_paragraph(style="List Number" if ordered else "List Bullet")
            inline(p,re.sub(r"^(\d+\. |- )","",line));np=p._p.get_or_add_pPr().get_or_add_numPr()
            il=OxmlElement("w:ilvl");il.set(qn("w:val"),"0");np.append(il)
            ni=OxmlElement("w:numId");ni.set(qn("w:val"),str(nums["decimal" if ordered else "bullet"]));np.append(ni)
        else:inline(doc.add_paragraph(),line)
        i+=1
    if name=="实验报告":
        doc.add_page_break();doc.add_heading("附录：关键界面",level=1)
        picture(doc,DOCS/"screenshots/cloud-inbox-desktop.png","云端收件与阅读（2026-11-19真实合成数据；非当前在线状态）")
        doc.add_paragraph("更多截图及来源说明见独立《界面截图册》。",style="Caption")
        picture(doc,DOCS/"screenshots/attachments-links-desktop.png","附件与安全链接（2026-11-18真实本机验收场景）")
    path=OUT/(name+".docx");doc.save(path);return path


def audit(paths):
    result={}
    for path in paths:
        doc=Document(path);assert len(doc.paragraphs)>10
        for sec in doc.sections:
            assert sec.page_width.twips==12240 and sec.page_height.twips==15840
            assert sec.left_margin.twips==sec.right_margin.twips==1440
        for t in doc.tables:
            widths=[int(g.get(qn("w:w"))) for g in t._tbl.tblGrid];assert sum(widths)==9360
            assert t._tbl.tblPr.find(qn("w:tblW")).get(qn("w:w"))=="9360"
            assert t._tbl.tblPr.find(qn("w:tblInd")).get(qn("w:w"))=="120"
            for row in t.rows:
                for j,cell in enumerate(row.cells):
                    assert int(cell._tc.get_or_add_tcPr().find(qn("w:tcW")).get(qn("w:w")))==widths[j]
        with zipfile.ZipFile(path) as z:
            assert z.testzip() is None;text=z.read("word/document.xml").decode("utf-8")
            assert not any(s in text for s in ["DB_PASSWORD=","MAIL_ADMIN_PASSWORD=","root_password"])
            if path.stem=="实验报告":
                for row in json.loads((DOCS/"检索实验结果.json").read_text(encoding="utf-8"))["datasets"]:
                    for key in ["listing_without_index","listing_with_index","keyword_without_index","keyword_with_mailbox_index"]:
                        for metric in ["p50_ms","p95_ms"]:assert f'{row[key][metric]:.4f}' in text
        result[path.name]={"paragraphs":len(doc.paragraphs),"tables":len(doc.tables),
            "images":len(doc.inline_shapes),"structural_check":"passed"}
    return result


def main():
    OUT.mkdir(exist_ok=True);shots=OUT/"screenshots";shots.mkdir(exist_ok=True)
    md=(DOCS/"界面截图说明.md").read_text(encoding="utf-8")
    names=re.findall(r"!\[[^]]*\]\(screenshots/([^)]+)\)",md)
    for name in names:shutil.copy2(DOCS/"screenshots"/name,shots/name)
    for name in SOURCES:shutil.copy2(DOCS/(name+".md"),OUT/(name+".md"))
    files=[export(name) for name in SOURCES];qa=audit(files)
    chapters=[]
    for part in re.split(r"(?m)^## ",md)[1:]:
        found=re.search(r"!\[([^]]*)\]\(screenshots/([^)]+)\)",part)
        if not found:continue
        label,image=found.groups();title,_,rest=part.partition("\n")
        caption=re.sub(r"!\[[^]]*\]\([^)]+\)","",rest).strip()
        chapters.append(f'<article><h2>{html.escape(title)}</h2><a href="screenshots/{image}"><img src="screenshots/{image}" alt="{html.escape(label)}"></a><p>{html.escape(caption)}</p></article>')
    style='body{margin:0;background:#f5f5f0;color:#303f34;font:16px/1.8 "Microsoft YaHei",sans-serif}main{max-width:1100px;margin:auto;padding:36px 24px}h1{font-size:30px}article{margin:44px 0;padding-top:24px;border-top:1px solid #d8ddd3}img{display:block;max-width:100%;max-height:800px;object-fit:contain;margin:18px auto;background:white}p{color:#626d60}a{color:inherit}'
    gallery='<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>简信界面截图册</title><style>'+style+'</style><main><h1>简信邮件系统 · 界面截图册</h1><p>2026-11-22整理。点击图片打开原图；包含历史运行与界面模拟，服务当前关闭。</p>'+"".join(chapters)+"</main></html>"
    (OUT/"界面截图册.html").write_text(gallery,encoding="utf-8")
    (OUT/"交付说明.md").write_text(
        "# 简信邮件系统交付材料\n\n四份Word文件与同名Markdown源文档：项目总结报告、演示流程、实验报告、界面截图说明。\n\n"
        "双击界面截图册.html离线浏览总览及11张原图。图片来源、时间与模拟范围已标明。\n\n"
        "实验性能数据来自既有JSON，未重跑业务。教师模板及姓名学号/真实分工需提交前填写。服务继续关闭。\n\n"
        "Word文件已做结构检查；本机缺LibreOffice/Word，渲染结果见交付验收.json。提交前请在Word/WPS复核分页。\n",encoding="utf-8")
    report={"date":"2026-11-22","source":"existing evidence; no restart or new mail","preset":PRESET,"docx":qa,
        "screenshots":len(names),"visual_qa":"selected original screenshots inspected; DOCX render pending availability",
        "privacy":"explicit allowlist; no runtime data,credentials,dumps,keys"}
    (OUT/"交付验收.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")
    print(json.dumps(qa,ensure_ascii=False))


if __name__=="__main__":main()
