"""生成可离线检查的千里目官网。只读取明确列出的公开素材，不复制整个源码或产物目录。"""
import argparse
import hashlib
from html import escape
from pathlib import Path
import re
from string import Template
from urllib.parse import quote

SITE = Path(__file__).resolve().parent
ROOT = SITE.parents[1]
PORTAL = ROOT / "apps/account/src/main/resources/static"
BRAND = ROOT / "apps/desktop/resources/brand"
ORIGIN = "https://qlm.zoumh.com"
OPERATOR = "千里目项目组"
CONTACT = "498735193@qq.com"
VERSION = "1.7.10"
ACCOUNT_AGREEMENT = "2026-12-13.1"
# 公开资源逐项列出，原始画稿、工作文件和生成说明不进入部署目录。
ARTWORK = ("scroll.webp", "duet.webp", "duet-small.webp", "bridge.webp", "sail.webp", "lookout.webp",
           "brush.woff2", "serif.woff2", "brush-license.txt", "serif-license.txt")
PAGES = {
    "home": ("产品介绍", "千里目远程桌面 · QianLiMu",
             "用电脑或 Android 手机连接已获授权的 Windows 桌面。局域网可直接连接，无需注册。了解内测、使用教程与账号服务。"),
    "download": ("下载与内测", "下载与内测", "申请 Windows x64 便携版与 Android ARM64 内测版，了解签名状态、使用限制和版本校验方法。"),
    "guide": ("使用教程", "使用教程", "从局域网首次连接开始，了解跨网络协助、QQ 邮箱登录、设备授权与常见问题。"),
    "support": ("服务支持", "服务支持", "联系千里目项目组，反馈问题、投诉举报、申请删除数据或自助注销账号。"),
    "open-source": ("开源许可", "开源许可与源码", "查看千里目远程桌面的 GPL-3.0-only 许可证、上游版权声明和对应版本源码获取方式。"),
    "terms": ("用户协议", "用户协议", "了解千里目远程桌面的服务范围、授权边界、账号管理、使用约定与争议处理。"),
    "privacy": ("隐私政策", "隐私政策", "按使用场景了解数据处理、保存期限、境外服务、账号注销和个人信息权利。"),
}
# 邮件仅在用户的邮件应用内起草。模板中没有用户输入或来自网址的参数。
DRAFTS = {
    "windows": ("申请 Windows 内测", f"内测申请 · Windows x64 · {VERSION}",
                "我想试用 Windows x64 便携版。\n系统版本（选填）\n使用场景（选填）"),
    "android": ("申请 Android 内测", f"内测申请 · Android ARM64 · {VERSION}",
                "我想试用 Android ARM64 控制端。\nAndroid 版本（选填）\n使用场景（选填）"),
    "source": ("申请对应源码", f"对应版本源码申请 · {VERSION}",
               "请提供下列千里目客户端对应的完整源码、构建说明及许可文件。\n"
               f"版本或构建号（如 {VERSION}）\n平台及文件名（如知道）\n文件 SHA-256（选填）"),
    "feedback": ("写反馈邮件", "客服与问题反馈", "平台与版本\n遇到的问题\n复现步骤（选填）\n希望获得的帮助"),
    "close": ("联系人工协助", "账号注销协助", "我希望注销千里目账号。\n自助操作遇到的困难\n请回复核验步骤。"),
    "delete": ("申请处理个人信息", "数据删除或其他个人信息请求",
               "请求类型（删除、查阅、更正、复制、限制处理、撤回同意等）\n涉及的服务、数据范围及大致时间\n希望得到的处理"),
    "report": ("写投诉邮件", "投诉与举报", "事件类型\n大致时间及所在时区\n经过和影响（请隐去无关个人信息）\n希望得到的处理"),
}


def path_for(key):
    return "/" if key == "home" else "/" + key + "/"


def icon(name, extra=""):
    return f'<svg class="ico {extra}" aria-hidden="true"><use href="#i-{name}"/></svg>'


def draft(key):
    label, topic, body = DRAFTS[key]
    subject = "千里目 · " + topic
    encoded = quote(body.replace("\n", "\r\n"), safe="")
    href = f"mailto:{CONTACT}?subject={quote(subject, safe='')}&amp;body={encoded}"
    return f"""<div class="draft">
      <div class="actions"><a class="btn solid" href="{href}">{icon("mail")}{escape(label)}</a>
      <button type="button" class="copy" data-template hidden>{icon("copy")}复制邮件模板</button></div>
      <details class="sample"><summary>查看收件人和模板</summary><div class="letter">收件人　{CONTACT}
主题　{escape(subject)}

{escape(body)}</div></details>
    </div>"""


def replace_once(value, old, new):
    if value.count(old) != 1:
        raise ValueError("账号页面结构已变更，请核对官网链接")
    return value.replace(old, new)


def account_page(index):
    # 保留账号页原有协议、勾选及验证码流程。公网补充网站入口，本地部署不依赖官网。
    index = replace_once(index, "<title>千里目 · 账号中心</title>",
                         '<meta name="robots" content="noindex">\n  <title>千里目 · 账号中心</title>')
    index = replace_once(index, 'aria-label="返回千里目账号中心"', 'aria-label="返回千里目官网"')
    index = replace_once(index, '千里之外，<br>近在眼前。', '千里之外<br><span>近在眼前</span>')
    index = replace_once(index, '<p id="wechat-note"',
                         '<p class="region">本站使用境外服务器。<a href="/privacy/#providers" class="link" '
                         'target="_blank" rel="noopener noreferrer">了解数据处理方式</a></p>\n        <p id="wechat-note"')
    index = replace_once(index, "<span>千里目远程桌面</span>",
                         '<a class="subtle" href="/">返回千里目官网</a>')
    for key in ("terms", "privacy"):
        label = PAGES[key][0]
        index = replace_once(index, f'<button class="subtle" data-doc="{key}">{label}</button>',
                             f'<a id="official-{key}" class="subtle" href="/{key}/" target="_blank" '
                             f'rel="noopener noreferrer">{label}</a>')
    return replace_once(index, '</footer>', '<a class="subtle" href="/support/" target="_blank" '
                        'rel="noopener noreferrer">客服与投诉</a>\n  </footer>')


def article(page, body):
    # 从正文的真实标题生成目录，改标题或锚点时目录自动同步。
    sections = re.findall(r'<h2 id="([a-z0-9-]+)">([^<]+)</h2>', body)
    if not sections or len(sections) != body.count("<h2"):
        raise ValueError(page + " 的章节缺少可链接标题")
    toc = "".join(f'<a href="#{key}">{label}</a>' for key, label in sections)
    label = PAGES[page][1]
    return f"""<div class="page-head"><div class="wrap"><h1>{label}</h1>
      <p>{PAGES[page][2]}</p></div></div>
      <div class="wrap reading">
        <aside><nav class="contents" aria-label="{label}目录"><strong>本页目录</strong>{toc}</nav></aside>
        <article>{body}</article>
      </div>"""


def title_for(key):
    title = PAGES[key][1]
    return title if key == "home" else title + " · 千里目远程桌面"


def public_content(parts):
    # 一个栏目只生成一次正文。直接打开链接和从菜单切换使用完全相同的内容。
    result = {}
    for key in PAGES:
        body = Template((SITE / "pages" / (key + ".html")).read_text("utf-8")).substitute(parts)
        if key not in ("home", "download"):
            body = article(key, body)
        result[key] = f'<main id="main" tabindex="-1">\n{body}\n</main>'
    return result


def other_pages(current, content):
    # 浏览器不会显示模板，也不会因模板中的图片提前下载首屏之外的资源。
    # 只包含公开页面。账号中心使用独立文档，不能进入此处。
    return "\n".join(
        f'<template data-path="{path_for(key)}" data-section="{key}" '
        f'data-title="{escape(title_for(key))}" data-description="{escape(PAGES[key][2])}">'
        f'{content[key]}</template>'
        for key in PAGES if key != current
    )


def render():
    portal = (PORTAL / "index.html").read_text("utf-8")
    # 复用项目内已授权的 Lucide 图标，保留原始的作者和许可说明。
    license_info = re.search(r"<metadata>.*?</metadata>", portal, re.S)[0]
    symbols = dict(re.findall(r'<symbol id="i-([a-z-]+)"(.*?)</symbol>', portal, re.S))
    names = ("user", "mail", "right", "device", "devices", "phone", "key", "help",
             "check", "download", "secure", "clock", "info", "window", "activity")
    svg = "".join(f'<symbol id="i-{name}"{symbols[name]}</symbol>' for name in names)
    svg += (SITE / "symbols.svg").read_text("utf-8")
    parts = {
        "contact": CONTACT, "operator": OPERATOR, "origin": ORIGIN, "version": VERSION,
        "agreement": ACCOUNT_AGREEMENT,
        "symbols": f'<svg xmlns="http://www.w3.org/2000/svg" class="symbols" aria-hidden="true">{license_info}{svg}</svg>',
        "up": icon("right", "up-arrow"),
        "copy_contact": f'<button type="button" class="copy" hidden data-address="{CONTACT}">{icon("copy")}复制邮箱</button>',
        **{name: icon(name) for name in (*names, "copy", "book", "connect", "arrow", "code", "play")},
        **{f"draft_{key}": draft(key) for key in DRAFTS},
    }
    layout = Template((SITE / "layout.html").read_text("utf-8"))
    files = {}
    content = public_content(parts)
    for key, (_, _, description) in PAGES.items():
        path = path_for(key)
        links = []
        for link, (label, *_) in PAGES.items():
            if link in ("privacy", "terms"):
                continue
            current = ' aria-current="page"' if link == key else ""
            links.append(f'<a href="{path_for(link)}"{current}>{label}</a>')
        # 仅首页有书法标题，其余页面不提前请求未使用的字体。
        brush = '<link rel="preload" href="/brush.woff2" as="font" type="font/woff2" crossorigin>\n  '
        html = layout.substitute(parts, title=title_for(key), description=description, path=path,
                                 section=key, content=content[key], other_pages=other_pages(key, content),
                                 home_preload=brush if key == "home" else "",
                                 navigation="".join(links))
        files[path[1:] + "index.html"] = html.encode()
    files["account/index.html"] = account_page(portal).encode()
    for name, source in {
        "site.css": SITE / "site.css", "site.js": SITE / "site.js",
        "qianlimu.svg": BRAND / "qianlimu.svg", "panorama.webp": BRAND / "panorama.webp",
        **{name: SITE / "assets" / name for name in ARTWORK},
        "landscape.webp": PORTAL / "landscape.webp", "portal.js": PORTAL / "portal.js",
        "desktop.png": ROOT / "docs/images/qianlimu-home.png", "GPL-3.0.txt": ROOT / "LICENSE",
    }.items():
        files[name] = source.read_bytes()
    files["portal.css"] = (PORTAL / "portal.css").read_bytes() + b"\n" + (SITE / "account.css").read_bytes()
    urls = "".join(f"<url><loc>{ORIGIN}{path_for(key)}</loc></url>\n" for key in PAGES)
    files["sitemap.xml"] = ('<?xml version="1.0" encoding="UTF-8"?>\n'
                            '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'
                            + urls + '</urlset>\n').encode()
    files["robots.txt"] = f"User-agent: *\nDisallow: /api/\nSitemap: {ORIGIN}/sitemap.xml\n".encode()
    return files


def manifest(files):
    return "".join(f"{hashlib.sha256(content).hexdigest()}  {name}\n" for name, content in sorted(files.items()))


def write(files):
    # 每次写入内容寻址的独立目录，旧版及其他构建产物一律保留。
    digest = hashlib.sha256(manifest(files).encode()).hexdigest()
    root = ROOT / "build/qianlimu-site"
    dest = root / digest[:16]
    if dest.resolve() != dest or root.resolve() != root:
        raise ValueError("官网目标目录不能经由链接")
    if not dest.exists():
        dest.mkdir(parents=True)
        for name, data in files.items():
            target = dest / name
            target.parent.mkdir(exist_ok=True)
            with target.open("xb") as stream:
                stream.write(data)
    paths = list(dest.rglob("*"))
    if any(p.resolve() != p or p.is_symlink() for p in paths):
        raise ValueError("官网目录不能包含链接")
    if {p.relative_to(dest).as_posix(): p.read_bytes() for p in paths if p.is_file()} != files:
        raise ValueError("官网目录不是本次构建的完整内容，已停止发布")
    return dest


def write_manifest(files):
    # 放在公开目录外，避免把内部核验文件一起复制到站点。
    dest = write(files).with_suffix(".sha256")
    if dest.is_symlink() or dest.resolve() != dest:
        raise ValueError("校验清单路径不能包含链接")
    data = manifest(files).encode()
    if not dest.exists():
        with dest.open("xb") as stream:
            stream.write(data)
    if dest.read_bytes() != data:
        raise ValueError("校验清单已被修改，请先核对已有记录")
    return dest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", action="store_true", help="同时在公开目录旁写入 SHA-256 清单")
    args = parser.parse_args()
    print((write_manifest if args.manifest else write)(render()))
