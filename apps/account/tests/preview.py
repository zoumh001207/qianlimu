"""检查预览页面、截图和校验清单。只读取打包目录中的公开文件，不启动客户端。"""
import argparse
from hashlib import sha256
import os
from pathlib import Path
import sys
from urllib.parse import unquote, urlsplit
from playwright.sync_api import expect, sync_playwright


ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "scripts"))
from package_account_preview import checked_manifest, output_version


def verify(folder):
    version = output_version(folder)
    checked, _ = checked_manifest(folder, version)
    print("公开文件校验通过", len(checked))


def exercise_viewer(page, output):
    # 并排的两张图可分别查看，退出后必须回到原来的分类和选中步骤。
    modal = page.locator("#viewer")
    stage = page.locator("#viewer-stage")
    picture = page.locator("#viewer-image")
    for width in (1440, 390, 320):
        page.set_viewport_size({"width":width, "height":930 if width>740 else 770})
        page.locator("#android").click()
        page.locator("#dots button").nth(1).click()
        for which, index in [("large", 2), ("second", 3)]:
            link = page.locator("#" + which)
            link.focus()
            page.keyboard.press("Enter")
            expect(modal).to_be_visible()
            expect(page.locator("#close-viewer")).to_be_focused()
            expect(picture).to_have_attribute("src", link.get_attribute("href"))
            expect(page.locator("#viewer-count")).to_have_text(f"{index} / 6")
            assert page.locator("#viewer-original").get_attribute("href") == link.get_attribute("href")
            picture.evaluate("image=>image.decode()")
            assert modal.evaluate("el=>el.scrollWidth<=el.clientWidth")
            assert stage.evaluate("el=>el.scrollWidth<=el.clientWidth && el.scrollHeight<=el.clientHeight")
            assert page.locator(".viewer-bar").evaluate_all("bars=>bars.every(el=>el.scrollWidth<=el.clientWidth)")
            if which == "large" and width in (1440, 390):
                page.screenshot(path=output / f"viewer-{width}.png")
            page.locator("#viewer-zoom").click()
            expect(page.locator("#viewer-zoom")).to_have_attribute("aria-pressed", "true")
            assert picture.evaluate("i=>i.clientWidth===i.naturalWidth && i.clientHeight===i.naturalHeight")
            assert stage.evaluate("el=>el.scrollHeight>el.clientHeight")
            stage.evaluate("s=>s.scrollTop=120")
            stage.focus()
            page.keyboard.press("ArrowRight")
            expect(page.locator("#viewer-count")).to_have_text(f"{index} / 6")
            page.locator("#viewer-next").click()
            expect(page.locator("#viewer-count")).to_have_text(f"{index+1} / 6")
            expect(page.locator("#viewer-zoom")).to_have_attribute("aria-pressed", "false")
            assert stage.evaluate("s=>s.scrollTop===0 && s.scrollLeft===0")
            page.keyboard.press("ArrowLeft")
            expect(picture).to_have_attribute("src", link.get_attribute("href"))
            page.keyboard.press("Escape")
            expect(modal).to_be_hidden()
            expect(link).to_be_focused()
            expect(page.locator("#counter")).to_have_text("2 / 4")
        page.locator("#web").click()
        page.locator("#large").click()
        page.locator("#viewer-prev").click()
        expect(page.locator("#viewer-count")).to_have_text("7 / 7")
        page.keyboard.press("ArrowRight")
        expect(page.locator("#viewer-count")).to_have_text("1 / 7")
        page.locator("#close-viewer").click()
        expect(modal).to_be_hidden()
    print("大图查看通过，双图独立放大、实际尺寸、方向键、循环切换和关闭回焦均已核对")


def exercise_setup(page, folder, output):
    # 所有输入都是保留的示例域名或无效字符串，测试上下文一直离线。
    page.goto((folder / "setup.html").as_uri(), wait_until="load")
    site = page.locator("#site")
    redirect = page.locator("#redirect")
    mode = lambda name: page.locator(f'input[value="{name}"]')
    expect(page.locator("h1")).to_have_text("正式登录接入清单")
    expect(page.locator("input[type=password], form, iframe")).to_have_count(0)
    expect(site).to_have_value("")
    expect(page.locator("#select")).to_be_disabled()
    expect(page.locator("#count")).to_have_text("0 / 12")
    page.locator("#example").click()
    expect(redirect).to_have_text("https://account.example.com/api/v1/wechat/callback")
    expect(page.locator("#site-error")).to_contain_text("演示域名")
    page.locator("#select").click()
    assert page.evaluate("String(getSelection())") == redirect.text_content()
    page.locator("#groups input").first.check()
    expect(page.locator("#count")).to_have_text("1 / 12")
    for selection, total in [("qq", 8), ("wechat", 7), ("both", 12)]:
        mode(selection).locator("..").click()
        expect(mode(selection)).to_be_checked()
        expect(page.locator("#count")).to_have_text(f"1 / {total}")
        expect(page.locator("#groups section:visible input")).to_have_count(total)
        expect(page.locator("#command")).to_have_text("python3 -B check_config.py --expect " + selection)
        assert page.locator("#callback").is_visible() == (selection != "qq")
        assert ("smtp" in page.locator("#settings").inner_text()) == (selection != "wechat")
        assert ("QLM_QQ_ONLY" in page.locator("#settings").inner_text()) == (selection != "wechat")
    page.locator("#clear").click()
    expect(page.locator("#clear")).to_be_disabled()
    for example in ["https://user:example@example.com", "http://account.example.com", "127.0.0.1", "0x7f.0.0.1",
                    "localhost", "test.localhost", "account.test", "foo.invalid", "bad .org", "abc..org", "-abc.org",
                    "a"*64+".org", "example.org:0", "example.org:65536", "example.org:0443", "example.org/a",
                    "example.org?x=123", "example.org#value", "example.org%2f", "example.org\\path", "<img>.com"]:
        site.fill(example)
        expect(site).to_have_attribute("aria-invalid","true")
        expect(page.locator("#select")).to_be_disabled()
        expect(redirect).to_have_text("填写域名后生成")
        assert example not in page.locator("aside").inner_text()
    site.fill(" HTTPS://ACCOUNT.Example.com:443/ ")
    expect(site).to_have_attribute("aria-invalid","false")
    expect(redirect).to_have_text("https://account.example.com/api/v1/wechat/callback")
    page.locator("#groups input").first.check()
    site.fill("login.example.org:8443")
    expect(page.locator("#count")).to_have_text("0 / 12")
    expect(redirect).to_have_text("https://login.example.org:8443/api/v1/wechat/callback")
    expect(page.locator("#domain-note")).to_have_text("授权回调域名　login.example.org")
    for mark in page.locator("#groups input").all():
        mark.check()
    expect(page.locator("#count")).to_have_text("12 / 12")
    expect(page.locator("#progress-note")).to_contain_text("正式环境验收")
    page.locator("#clear").click()
    page.locator("#example").click()
    page.locator("#groups input").first.check()
    page.evaluate("window.scrollTo(0,0)")
    for width in (1440, 1024, 768, 390, 320):
        page.set_viewport_size({"width":width,"height":920})
        for key in ["html",".top","fieldset",".site-input","#redirect","#command","#groups"]:
            assert page.locator(key).evaluate("el=>el.scrollWidth<=el.clientWidth"), (width,key)
        if width in (1440,390,320):
            page.screenshot(path=output / f"setup-{width}.png")
    jump = page.locator(".to-tasks")
    expect(jump).to_be_visible()
    jump.focus()
    page.keyboard.press("Enter")
    expect(page.locator("#tasks h2").first).to_be_in_viewport()
    site.fill(("q"*60+".")*3+"example.com:8443")
    expect(site).to_have_attribute("aria-invalid","false")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    page.emulate_media(media="print")
    expect(page.locator("nav")).to_be_hidden()
    expect(page.locator("#site")).to_be_hidden()
    expect(redirect).to_be_visible()
    page.emulate_media(media="screen")
    page.locator("#groups input").first.check()
    page.reload()
    expect(site).to_have_value("")
    expect(page.locator("#count")).to_have_text("0 / 12")
    expect(redirect).to_have_text("填写域名后生成")
    print("离线接入清单通过，三种方式、域名和端口、勾选进度、刷新清理、回调地址和打印均已校验")


def exercise_package_check(page, folder, output):
    page.locator("#integrity summary").click()
    picker = page.locator("#check-files")
    summary = page.locator("#check-summary")
    results = page.locator("#check-results")
    choose = page.locator("#select-files")
    clear = page.locator("#clear-check")
    expect(choose).to_be_visible()
    expect(summary).to_contain_text("尚未选择")
    links = page.locator(".downloads a[download]").all()
    paths = [folder / link.get_attribute("href") for link in links]
    assert len(paths) == 3
    for path,link in zip(paths,links):
        assert path.stat().st_size == int(link.get_attribute("data-bytes"))
        assert link.get_attribute("data-sha256") == sha256(path.read_bytes()).hexdigest()
    with page.expect_file_chooser() as chooser:
        choose.click()
    chooser.value.set_files(paths)
    expect(summary).to_contain_text("3 个与清单一致", timeout=18000)
    expect(results.locator('[data-state="ok"]')).to_have_count(3)
    assert picker.evaluate("e => !e.value && !e.files.length")
    for width in (1440,1024,768,390,320):
        page.set_viewport_size({"width":width,"height":900})
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), width
        if width in (1440,320):
            page.locator("#integrity").screenshot(path=output / f"integrity-{width}.png")
    clear.click()
    expect(choose).to_be_focused()
    expect(results.locator("li")).to_have_count(0)
    name = paths[0].name
    sample = {"name":name,"mimeType":"application/zip","buffer":b"short"}
    # 未识别文件、重复文件和长度不同的文件都不读取内容。
    page.evaluate("""() => {
        window.reads = 0;
        window.readOriginal = File.prototype.arrayBuffer;
        File.prototype.arrayBuffer = function() { window.reads++; return readOriginal.call(this); };
    }""")
    picker.set_input_files([{**sample, "name":"unrelated.zip"}])
    expect(summary).to_contain_text("未读取文件")
    assert "unrelated" not in page.locator("body").inner_text()
    picker.set_input_files([sample,sample])
    expect(summary).to_contain_text("重复")
    picker.set_input_files(sample)
    expect(results).to_contain_text("大小不符")
    assert page.evaluate("reads") == 0
    # 在内存中生成等长的错误内容，不修改实际交付文件。
    page.evaluate("""() => {
        const link = document.querySelector('.downloads a[download]');
        const list = new DataTransfer();
        list.items.add(new File([new Uint8Array(Number(link.dataset.bytes))],link.getAttribute('href')));
        const input = document.getElementById('check-files');
        input.files = list.files;
        input.dispatchEvent(new Event('change'));
    }""")
    expect(results).to_contain_text("摘要不符", timeout=9000)
    expect(summary).to_contain_text("请勿运行")
    assert page.evaluate("reads") == 1
    # 等待读取时主动清除，迟到的结果不能再次显示。
    page.evaluate("""() => {
        File.prototype.arrayBuffer = () => new Promise(resolve => { window.deliverRead = resolve; });
    }""")
    picker.set_input_files(paths[0])
    expect(choose).to_be_disabled()
    clear.click()
    page.evaluate("() => { deliverRead(new ArrayBuffer(32)); File.prototype.arrayBuffer = readOriginal; }")
    expect(summary).to_contain_text("尚未选择")
    expect(results.locator("li")).to_have_count(0)
    expect(choose).to_be_enabled()
    assert not page.evaluate("localStorage.length || sessionStorage.length")
    print("离线校验通过，三个真实文件、不同名、重名、截断、等长改动及主动清除后迟到的结果均已核验")


def exercise(browser, folder, output):
    errors = []
    context = browser.new_context(locale="zh-CN", viewport={"width": 1440, "height": 980})
    context.set_offline(True)
    page = context.new_page()
    page.on("pageerror", lambda event: errors.append(type(event).__name__))
    page.on("request", lambda request: errors.append("请求了外部资源") if not request.url.startswith("file:") else None)
    page.on("console", lambda message: errors.append(message.text[:115]) if message.type == "error" else None)
    try:
        page.goto((folder / "index.html").as_uri(), wait_until="load")
        page.set_default_timeout(4000)
        counts = {"web":6, "desktop":10, "android":4, "admin":15}
        expect(page.locator("#dots button")).to_have_count(counts["web"])
        for link in page.locator("a[href]").all():
            href = link.get_attribute("href")
            if href.startswith("#"):
                assert page.locator(href).count() == 1
            elif urlsplit(href).scheme:
                assert href == "http://127.0.0.1:18581/"
            else:
                assert (folder / unquote(href)).exists(), href
        # 首屏和下载中心必须提供同一个 Windows 文件，窄屏导航应能用键盘开合。
        shortcut = page.locator('.hero [download]')
        assert shortcut.get_attribute("href") == page.locator("#windows-package").get_attribute("href")
        assert page.locator(".downloads .size").evaluate_all("items => items.every(item => item.textContent.includes('MiB'))")
        assert page.evaluate("""async () => {
            const image = new Image();
            image.src = 'images/panorama.webp';
            await image.decode();
            return image.naturalWidth >= 1600 && image.naturalWidth / image.naturalHeight >= 2.8;
        }""")
        expect(page.locator("#web")).to_have_attribute("aria-selected", "true")
        page.locator("#dots button").first.focus()
        page.keyboard.press("End")
        expect(page.locator("#dots button").last).to_have_attribute("aria-current", "true")
        page.keyboard.press("ArrowRight")
        expect(page.locator("#dots button").first).to_be_focused()
        page.emulate_media(reduced_motion="reduce")
        # 方向改变时，已选中的最后一步仍应出现在横向或纵向目录中。
        page.locator("#admin").click()
        page.locator("#dots button").first.focus()
        page.keyboard.press("End")
        for width in (390, 1024, 320, 1440):
            page.set_viewport_size({"width":width, "height":844})
            current = page.locator("#dots button").last
            expect(current).to_be_focused()
            expect(current).to_have_attribute("aria-current", "true")
            expect(current).to_be_in_viewport(ratio=0.97)
        page.locator("#web").click()
        for width in (1440, 1280, 1024, 820, 768, 740, 430, 390, 360, 320):
            page.set_viewport_size({"width":width,"height":900 if width>740 else 844})
            page.evaluate("window.scrollTo(0,0)")
            expect(shortcut).to_be_in_viewport()
            if width <= 820:
                toggle = page.locator("#nav-toggle")
                toggle.focus()
                page.keyboard.press("Enter")
                expect(page.locator("#site-nav")).to_be_visible()
                expect(toggle).to_have_attribute("aria-expanded", "true")
                assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), width
                page.keyboard.press("Tab")
                expect(page.locator("#site-nav a").first).to_be_focused()
                if width in (390, 320):
                    page.screenshot(path=output / f"menu-{width}.png")
                page.keyboard.press("Escape")
                expect(page.locator("#site-nav")).to_be_hidden()
                expect(toggle).to_be_focused()
            else:
                expect(page.locator("#site-nav")).to_be_visible()
            assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), width
            if width in (1440,1024,768,390,320):
                page.evaluate("document.activeElement.blur()")
                page.screenshot(path=output / f"home-{width}.png", animations="disabled")
        for width in (1440, 1024, 768, 390, 320):
            page.set_viewport_size({"width": width, "height": 980 if width > 740 else 844})
            for key, slides in counts.items():
                tab = page.locator("#" + key)
                tab.click()
                assert tab.evaluate("el => el.scrollWidth <= el.clientWidth"), (width, key)
                expect(page.locator("#" + key)).to_have_attribute("aria-selected", "true")
                expect(page.locator("#dots button")).to_have_count(slides)
                seen = set()
                for index in range(slides):
                    # 直接等待图片解码完成，离线页面继续禁止动态脚本求值。
                    page.locator("img").evaluate_all("list => Promise.all(list.map(image => image.decode()))")
                    assert page.locator("#large").get_attribute("href") == page.locator("#shot").get_attribute("src")
                    if page.locator("#second").is_visible():
                        assert page.locator("#second").get_attribute("href") == page.locator("#side").get_attribute("src")
                    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), (width, key, index)
                    assert page.locator("#large").is_visible()
                    # 竖屏截图不得缩在横屏框的中央。即使只展示一张也要留足阅读宽度。
                    assert page.locator("#shot").evaluate("""image => {
                        const viewer = image.closest('#gallery');
                        const single = image.naturalHeight > image.naturalWidth && !viewer.classList.contains('dual');
                        if (single !== viewer.classList.contains('portrait')) return false;
                        const area = image.getBoundingClientRect();
                        return !single || innerWidth > 540 || area.height >= area.width * 1.1;
                    }"""), (width, key, index, "竖屏占比过小")
                    shot = page.locator("#shot").get_attribute("src")
                    assert shot not in seen and shot.startswith("images/"), (width, key, index)
                    seen.add(shot)
                    expect(page.locator("#dots button").nth(index)).to_have_attribute("aria-current","true")
                    expect(page.locator("#counter")).to_have_text(f"{index+1} / {slides}")
                    assert page.locator("#dots [aria-current=true]").evaluate("""item => {
                        const box = item.getBoundingClientRect(), view = item.parentElement.getBoundingClientRect();
                        return box.left >= view.left-1 && box.right <= view.right+1 &&
                               box.top >= view.top-1 && box.bottom <= view.bottom+1;
                    }"""), (width, key, index, "目录选项被裁切")
                    if (width, key, index) in [(1440, "web", 0), (1024, "android", 1),
                                                (390, "android", 2), (320, "desktop", 2)]:
                        page.screenshot(path=output / f"gallery-{key}-{width}.png", full_page=True)
                    page.locator("#next").click()
                page.locator("#prev").click()
                expect(page.locator("#dots button").last).to_have_attribute("aria-current", "true")
        page.locator("#web").focus()
        page.keyboard.press("ArrowDown")
        expect(page.locator("#desktop")).to_be_focused()
        page.keyboard.press("End")
        expect(page.locator("#admin")).to_be_focused()
        assert not errors, errors[:2]
        print(f"离线预览页通过，5 档宽度、{sum(counts.values())} 组画面、键盘导航及本地链接均已校验")
        exercise_viewer(page, output)
        assert not errors, errors[:2]
        exercise_package_check(page, folder, output)
        assert not errors, errors[:2]
        exercise_setup(page, folder, output)
        assert not errors, errors[:2]
        # 核对纯静态验收页、文件摘要、移动布局和打印样式，确保无外部资源。
        page.goto((folder / "verification.html").as_uri(), wait_until="load")
        expect(page.locator("h1")).to_have_count(1)
        expect(page.locator("script")).to_have_count(0)
        expect(page.locator("#hashes dd")).to_have_count(3)
        headings = page.locator("article h2").all_inner_texts()
        assert page.locator(".contents a").all_inner_texts() == headings + ["文件校验"]
        assert "@@" not in page.locator("main").inner_text()
        for link in page.locator("a[href]").all():
            href = link.get_attribute("href")
            if href.startswith("#"):
                assert page.locator(href).count() == 1
            elif urlsplit(href).scheme:
                assert href == "http://127.0.0.1:18581/"
            else:
                path = (folder / unquote(href)).resolve()
                assert path.is_relative_to(folder) and path.is_file()
        for entry in page.locator("#hashes dt").all():
            filename = entry.locator("a").get_attribute("href")
            assert entry.inner_text() == filename
            actual = entry.evaluate("item => item.nextElementSibling.textContent")
            assert sha256((folder / filename).read_bytes()).hexdigest() == actual
        for width in (1440, 1024, 768, 390, 320):
            page.set_viewport_size({"width": width, "height": 900})
            assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), width
            assert page.locator(".top").evaluate("el => el.scrollWidth <= el.clientWidth")
            if width in (1440, 320):
                page.screenshot(path=output / f"receipt-{width}.png")
        page.locator(".contents a").last.focus()
        page.keyboard.press("Enter")
        expect(page.locator("#hashes h2")).to_be_in_viewport()
        page.emulate_media(media="print")
        expect(page.locator(".contents")).to_be_hidden()
        expect(page.locator("nav")).to_be_hidden()
        expect(page.locator("#hashes")).to_be_visible()
        assert not errors, errors[:2]
        print("离线验收页通过，3 个包的校验值、本地链接、5 档宽度和打印布局已核对")
    finally:
        context.close()


def main():
    if not __debug__:
        raise SystemExit("请启用测试断言")
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path)
    folder = parser.parse_args().folder.absolute()
    verify(folder)
    output = Path(__file__).resolve().parents[1] / "target/browser"
    output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as pw:
        channel = os.getenv("QLM_TEST_BROWSER", "chrome")
        browser = pw.chromium.launch(headless=True, **({"channel": channel} if channel != "chromium" else {}))
        try:
            exercise(browser, folder, output)
        finally:
            browser.close()


if __name__ == "__main__":
    main()
