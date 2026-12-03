"""抓取教务处公开正文页，清洗后存进 corpus/。

只抓 HTML 正文页——PDF 附件需要验证码，拿不到，也不该绕。
每篇存成 `<标题>-<日期>.md`，标题和日期从页面提取。

用法：
    py -3 scripts/fetch_corpus.py --limit 40
    py -3 scripts/fetch_corpus.py --only 学籍管理
"""
import argparse
import html
import os
import re
import sys
import time
import urllib.parse
import urllib.request

BASE = "https://jwc.hnist.cn"

# 栏目 -> corpus 子目录
SECTIONS = {
    "/gzzd/zhgl.htm": ("规章制度-综合管理", "03-学籍管理"),
    "/gzzd/jxyxgl.htm": ("规章制度-教学运行", "01-教学管理"),
    "/gzzd/kwgl.htm": ("规章制度-考务", "04-考试与成绩"),
    "/gzzd/xjgl.htm": ("规章制度-学籍", "03-学籍管理"),
    "/gzzd/sjjxgl.htm": ("规章制度-实践教学", "01-教学管理"),
    "/bszn/xjydxlzm.htm": ("办事指南-学籍异动", "03-学籍管理"),
    "/bszn/swbllc.htm": ("办事指南-事务办理", "02-选课办理"),
    "/bszn/xfjdjsff.htm": ("办事指南-学分绩点", "04-考试与成绩"),
    "/bszn/xl.htm": ("办事指南-校历", "07-校园服务"),
    "/bszn/zxsj.htm": ("办事指南-作息时间", "07-校园服务"),
    "/bszn/kbcx.htm": ("办事指南-课表查询", "01-教学管理"),
    "/bszn/ksbmjap.htm": ("办事指南-考试报名", "04-考试与成绩"),
    "/rcpy/pyfa.htm": ("人才培养-培养方案", "01-教学管理"),
    "/rcpy/kcbz.htm": ("人才培养-课程标准", "01-教学管理"),
    "/xzzx/xsxz.htm": ("下载中心-学生下载", "07-校园服务"),
    "/zlgl/zcwj.htm": ("质量管理-政策文件", "01-教学管理"),
}

UA = {"User-Agent": "Mozilla/5.0 (corpus-import; educational)"}


def fetch(url, timeout=30):
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read().decode("utf-8", "ignore")


def list_articles(list_html):
    """从栏目页提取 (标题, 链接, 日期)。"""
    items = []
    for m in re.finditer(
            r'<a[^>]+href="([^"]*?/info/\d+/\d+\.htm)"[^>]*>(.*?)</a>\s*(?:</?[^>]+>\s*)*(\d{4}年\d{2}月\d{2}日)?',
            list_html, re.S):
        href, title, date = m.group(1), m.group(2), m.group(3) or ""
        title = re.sub(r"<[^>]+>", "", title).strip()
        if not title or len(title) < 4:
            continue
        if href.startswith("/"):
            href = BASE + href
        elif not href.startswith("http"):
            href = BASE + "/" + href.lstrip("../")
        items.append((title, href, date))
    # 去重（同一链接可能被多个正则命中）
    seen, unique = set(), []
    for item in items:
        if item[1] in seen:
            continue
        seen.add(item[1])
        unique.append(item)
    return unique


def extract_body(page_html):
    """抽取 v_news_content 正文，去脚本样式和标签。"""
    m = re.search(r'<div class="v_news_content">(.*?)</div>\s*</div>\s*</div>', page_html, re.S)
    if not m:
        m = re.search(r'<div class="v_news_content">(.*?)</div>', page_html, re.S)
    if not m:
        return ""
    body = m.group(1)
    body = re.sub(r"<script.*?</script>", "", body, flags=re.S)
    body = re.sub(r"<style.*?</style>", "", body, flags=re.S)
    body = re.sub(r"<br\s*/?>", "\n", body)
    body = re.sub(r"</(p|div|tr|h\d)>", "\n", body)
    body = re.sub(r"</t[dh]>", " | ", body)
    body = re.sub(r"<[^>]+>", "", body)
    body = html.unescape(body)
    body = re.sub(r"[ \t\u3000]+", " ", body)
    body = re.sub(r"\n{3,}", "\n\n", body)
    return body.strip()


def find_pdf(page_html):
    """正文页里嵌入的 PDF 直链。教务处用 pdfjs viewer，file= 后面是 URL 编码的路径。"""
    m = re.search(r"file=(%2F[^&""']+?\.pdf)", page_html, re.I)
    if m:
        return BASE + urllib.parse.unquote(m.group(1))
    m = re.search(r'src="([^"]*?/__local/[^"]+?\.pdf)"', page_html, re.I)
    if m:
        path = m.group(1)
        return path if path.startswith("http") else BASE + path
    return None


def download(url, dest):
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=60) as resp:
        data = resp.read()
    with open(dest, "wb") as f:
        f.write(data)
    return len(data)


def safe_name(title):
    name = re.sub(r'[\\/:*?"<>|]', "_", title)
    return name[:80].strip()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--limit", type=int, default=40)
    ap.add_argument("--only", default="")
    args = ap.parse_args()

    root = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "corpus")
    saved = skipped = failed = 0

    for path, (label, subdir) in SECTIONS.items():
        if args.only and args.only not in label:
            continue
        target = os.path.join(root, subdir)
        os.makedirs(target, exist_ok=True)
        try:
            articles = list_articles(fetch(BASE + path))
        except Exception as e:
            print(f"  列表失败 {label}：{e}")
            continue
        print(f"\n[{label}] 发现 {len(articles)} 篇")
        for title, url, date in articles:
            if saved >= args.limit:
                print(f"\n已达上限 {args.limit} 篇")
                print(f"新增 {saved}，跳过 {skipped}，失败 {failed}")
                return
            filename = safe_name(f"{title}-{date}" if date else title) + ".md"
            dest = os.path.join(target, filename)
            if os.path.exists(dest):
                skipped += 1
                continue
            try:
                page = fetch(url)
            except Exception as e:
                print(f"  FAIL {title}：{e}")
                failed += 1
                continue
            body = extract_body(page)
            if len(body) < 80:
                # 正文抓不到时通常是 PDF 内嵌：下载原件，由导入脚本解析
                pdf = find_pdf(page)
                if pdf:
                    pdf_dest = os.path.join(target, safe_name(title) + ".pdf")
                    if os.path.exists(pdf_dest):
                        skipped += 1
                        continue
                    try:
                        size = download(pdf, pdf_dest)
                        print(f"  PDF  {title}（{size // 1024} KB）")
                        saved += 1
                        time.sleep(0.3)
                        continue
                    except Exception as e:
                        print(f"  FAIL {title} 下载 PDF：{e}")
                        failed += 1
                        continue
                print(f"  SKIP {title}（正文过短且无 PDF）")
                failed += 1
                continue
            with open(dest, "w", encoding="utf-8") as f:
                f.write(f"# {title}\n\n")
                f.write(f"> 来源：{url}\n")
                if date:
                    f.write(f"> 发布日期：{date}\n")
                f.write("\n" + body + "\n")
            print(f"  OK   {title}（{len(body)} 字）")
            saved += 1
            time.sleep(0.3)

    print(f"\n新增 {saved}，跳过 {skipped}，失败 {failed}")


if __name__ == "__main__":
    main()
