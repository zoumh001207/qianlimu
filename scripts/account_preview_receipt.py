"""生成不依赖脚本和网络的验收页。当前构建与报告不匹配时只展示通用核验说明。"""
from hashlib import sha256
from html import escape
from itertools import groupby
from pathlib import PurePosixPath
import re


LOCAL_PORTAL = "http://127.0.0.1:18581/"
INLINE = re.compile(r"`([^`\n]+)`|\[([^\[\]\n]+)\]\(([^()\n]+)\)")


def evidence_name(packages):
    # 以实际交付包而非版本号关联记录，避免同版本重新打包后沿用之前的测试结论。
    value = sha256()
    for filename, digest in sorted(packages.items()):
        if (not re.fullmatch(r"QianLiMu-[a-zA-Z0-9.-]+\.(?:apk|zip)", filename)
                or PurePosixPath(filename).name != filename or not re.fullmatch(r"[a-f0-9]{64}", digest)):
            raise ValueError("构建校验信息无效")
        value.update(f"{digest}  {filename}\n".encode("ascii"))
    if len(packages) != 3:
        raise ValueError("预览版需同时核对三个交付包")
    return value.hexdigest() + ".md"


def rich_text(text, allowed):
    # 只支持段内代码和已知交付链接。报告正文不能注入 HTML、任意路径或外部脚本。
    cursor = 0
    chunks = []
    for token in INLINE.finditer(text):
        chunks.append(escape(text[cursor:token.start()]))
        code, label, url = token.groups()
        if code is not None:
            chunks.append("<code>" + escape(code) + "</code>")
        elif url == LOCAL_PORTAL:
            chunks.append(f'<a href="{url}" rel="noopener noreferrer" target="_blank">{escape(label)}</a>')
        elif url in allowed:
            chunks.append(f'<a href="{escape(url)}">{escape(label)}</a>')
        else:
            raise ValueError("验收记录含未列入交付清单的链接")
        cursor = token.end()
    chunks.append(escape(text[cursor:]))
    return "".join(chunks)


def block_type(line):
    for kind in ("## ", "- ", "|", "# "):
        if line.startswith(kind):
            return kind
    return "p" if line else ""


def report_html(markdown, packages, template, version, detailed=False):
    evidence_name(packages)
    allowed = set(packages) | {
        "index.html", "setup.html", "SHA256SUMS.txt", "account/start-preview.cmd", "account/使用说明.md",
        "account/LICENSE", "account/PRIVACY.md", "account/qianlimu-account.jar",
    }
    lines = [line.strip() for line in markdown.strip().splitlines()]
    if not lines or not lines[0].startswith("# ") or not lines[0][2:].strip():
        raise ValueError("验收记录应以一级标题开始")
    title = escape(lines[0][2:])
    result = []
    contents = []
    for kind, group in groupby(lines[1:], block_type):
        block = list(group)
        if not kind:
            continue
        if kind == "## ":
            # 锚点只取序号，标题按普通文本转义；无需脚本也可以跳转章节和打印。
            for line in block:
                number = len(contents) + 1
                text = escape(line[3:])
                result.append(f'<h2 id="part-{number}">{text}</h2>')
                contents.append(f'<a href="#part-{number}">{text}</a>')
        elif kind == "- ":
            result.append("<ul>")
            result.extend("<li>" + rich_text(line[2:], allowed) + "</li>" for line in block)
            result.append("</ul>")
        elif kind == "|":
            rows = [line[1:-1].split("|") for line in block]
            if (len(rows) < 3 or any(not line.endswith("|") for line in block)
                    or any(len(row) != 2 for row in rows)
                    or any(not re.fullmatch(r"\s*-{3,}\s*", cell) for cell in rows[1])):
                raise ValueError("验收结果表应包含两列、表头和分隔行")
            result.append('<table><thead><tr>' + "".join(
                f'<th scope="col">{escape(cell.strip())}</th>' for cell in rows[0]) + "</tr></thead><tbody>")
            for left, right in rows[2:]:
                result.append(f'<tr><th scope="row">{rich_text(left.strip(), allowed)}</th>'
                              f'<td>{rich_text(right.strip(), allowed)}</td></tr>')
            result.append("</tbody></table>")
        elif kind == "p":
            result.extend("<p>" + rich_text(line, allowed) + "</p>" for line in block)
        else:
            raise ValueError("每份报告只能有一个一级标题")
    rows = []
    for name, digest in sorted(packages.items()):
        rows.append(f'<dt><a href="{name}" download>{name}</a></dt><dd><code>{digest}</code></dd>')
    values = {"TITLE": title, "VERSION": escape(version), "REPORT": "\n".join(result),
              "CONTENTS": "\n".join(contents),
              "HASHES": "\n".join(rows), "KIND": "验收记录" if detailed else "核对说明"}
    # 不对替换后的正文二次求值。
    return re.sub(r"@@([A-Z]+)@@", lambda m: values[m[1]], template)
