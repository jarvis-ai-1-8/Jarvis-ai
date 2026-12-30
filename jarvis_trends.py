"""Live-only adapter of jarvis-ai-1-8/antigem_plugins facebook-automation/
mcp_server/trend_reach_engine.py @ f0bfc9c. No simulated posts or scores."""
import concurrent.futures as cf
import datetime as dt
import email.utils
import json
import re
import time
import urllib.parse as url
import urllib.request
import xml.etree.ElementTree as ET

DOMAINS = {"Facebook":"facebook.com", "Instagram":"instagram.com", "X":"x.com",
           "Reddit":"reddit.com", "YouTube":"youtube.com"}
POOL = cf.ThreadPoolExecutor(max_workers=12, thread_name_prefix="public-feed")

def fetch(address):
    req = urllib.request.Request(address, headers={"User-Agent":"DeepDivePersonalReader/3.11", "Accept-Language":"en-US"})
    with urllib.request.urlopen(req, timeout=2.8) as stream:
        raw = stream.read(3500001)
    if len(raw)>3500000:
        return ""
    return raw.decode("utf-8", "replace")

def indexed(platform, topic):
    q = url.quote(f"site:{DOMAINS[platform]} {topic} when:24h")
    raw = fetch(f"https://news.google.com/rss/search?q={q}&hl=en-US&gl=US&ceid=US:en")
    if "<!DOCTYPE" in raw.upper():
        return []
    out = []
    tokens = [w.casefold() for w in re.findall(r"[\w\u0900-\u097f]{3,}", topic or "")]
    for item in ET.fromstring(raw).findall(".//item"):
        try:
            stamp = email.utils.parsedate_to_datetime(item.findtext("pubDate")).timestamp()
            link = item.findtext("link","")
            title = item.findtext("title","").strip()
            if tokens and not any(tok in title.casefold() for tok in tokens):
                continue
            if title and link.startswith("https://news.google.com/") and 0 <= time.time()-stamp <= 86400:
                out.append((platform+" · Google News",title,link,stamp))
        except (ValueError,TypeError,OverflowError):
            continue
    return out

def wikipedia(topic):
    if not topic:
        return []
    slug = url.quote(topic[:1].upper() + topic[1:].replace(" ", "_"))
    data = json.loads(fetch("https://en.wikipedia.org/api/rest_v1/page/summary/" + slug))
    extract = (data.get("extract") or "").strip()
    title = (data.get("title") or topic).strip()
    page_url = (data.get("content_urls") or {}).get("desktop", {}).get("page", "")
    if extract and page_url.startswith("https://"):
        return [("Wikipedia · Summary", f"{title}: {extract[:140]}", page_url, None)]
    return []

def duckduckgo(topic):
    if not topic:
        return []
    data = json.loads(fetch("https://api.duckduckgo.com/?q=" + url.quote(topic) + "&format=json&no_html=1&skip_disambig=1"))
    abstract = (data.get("AbstractText") or "").strip()
    link = (data.get("AbstractURL") or "").strip()
    if abstract and link.startswith("https://"):
        return [("DuckDuckGo · Instant", abstract[:170], link, None)]
    return []

def hackernews(topic):
    if not topic:
        return []
    data = json.loads(fetch("https://hn.algolia.com/api/v1/search?query=" + url.quote(topic) + "&hitsPerPage=4"))
    out = []
    for hit in data.get("hits", []):
        title = (hit.get("title") or "").strip()
        oid = hit.get("objectID", "")
        link = hit.get("url") or f"https://news.ycombinator.com/item?id={oid}"
        if title and link.startswith("https://"):
            out.append(("Hacker News · Discussion", title[:170], link, None))
    return out

def openlibrary(topic):
    if not topic:
        return []
    data = json.loads(fetch("https://openlibrary.org/search.json?q=" + url.quote(topic) + "&limit=3"))
    out = []
    for doc in data.get("docs", [])[:2]:
        title = (doc.get("title") or "").strip()
        key = doc.get("key", "")
        if title and key.startswith("/works/"):
            out.append(("OpenLibrary · Book", title[:170], "https://openlibrary.org" + key, None))
    return out

def reddit(topic):
    # Official JSON endpoint may return HTML challenges to unauthenticated clients;
    # fall back cleanly to Google News RSS `site:reddit.com` instead of failing.
    try:
        route = "search.json?q="+url.quote(topic)+"&sort=hot&t=day&limit=15" if topic else "r/popular/hot.json?limit=20"
        raw = fetch("https://www.reddit.com/"+route)
        if raw.lstrip().startswith("{"):
            data = json.loads(raw)
            out = []
            for row in data["data"]["children"]:
                item = row["data"]
                path = item.get("permalink","")
                stamp = item.get("created_utc",0)
                if path.startswith("/r/") and not item.get("over_18") and 0 <= time.time()-stamp <= 86400:
                    out.append(("Reddit · Hot",item["title"],"https://www.reddit.com"+path,stamp))
            if out:
                return out
    except Exception:
        pass
    return indexed("Reddit", topic)

def youtube(topic):
    html = fetch("https://www.youtube.com/results?search_query="+url.quote(topic or "trending")+"&sp=CAISAhAB")
    match = re.search(r'(?:(?:var )?ytInitialData|window\["ytInitialData"\])\s*=\s*',html)
    if not match:
        return []
    data,_ = json.JSONDecoder().raw_decode(html[match.end():])
    sections = data["contents"]["twoColumnSearchResultsRenderer"]["primaryContents"]["sectionListRenderer"]["contents"]
    out = []
    for section in sections:
        for item in section.get("itemSectionRenderer",{}).get("contents",[]):
            v = item.get("videoRenderer",{})
            vid = v.get("videoId","")
            title = "".join(r.get("text","") for r in v.get("title",{}).get("runs",[]))
            age = v.get("publishedTimeText",{}).get("simpleText","")
            m = re.fullmatch(r"(\d+)\s*(seconds?|minutes?|hours?|s|m|h) ago",age)
            if m and title and re.fullmatch(r"[\w-]{11}",vid):
                seconds = int(m[1])*{"s":1,"m":60,"h":3600}[m[2][0]]
                if seconds < 86400:
                    out.append(("YouTube · "+age,title,"https://www.youtube.com/watch?v="+vid,None))
    return out

def search(question, budget=3.4):
    if not 1 <= len(question) <= 350:
        return "[]"
    for term, name in (("यूट्यूब","YouTube"),("इंस्टाग्राम","Instagram"),("फेसबुक","Facebook"),("ट्विटर","X"),("रेडिट","Reddit")):
        question = question.replace(term,name)
    question = re.sub(r"(?i)\btwitter\b","X",question)
    explicit = [p for p in DOMAINS if re.search(r"(?i)\b"+p+r"\b",question)]
    platforms = explicit or list(DOMAINS)
    topic = re.sub(r"(?i)\b(?:facebook|instagram|reddit|youtube|x|what['’]?s|is|what|show|me|the|in|on|today|latest|right|now|and|for|top|about|trending|trends?|topics?|news|ideas?|viral|search|please|batao|kya|hai|par|ka|ki)\b|आज|ट्रेंडिंग|क्या|है|बताओ|अभी|पर|चल रहा"," ",question)
    topic = " ".join(re.sub(r"[^\w\s\u0900-\u097f-]"," ",topic).split())[:90]
    jobs = [POOL.submit(indexed,p,topic) for p in platforms]
    if "Reddit" in platforms:
        jobs.append(POOL.submit(reddit,topic))
    if "YouTube" in platforms:
        jobs.append(POOL.submit(youtube,topic))
    if not explicit and topic:
        jobs.append(POOL.submit(openlibrary,topic))
        jobs.append(POOL.submit(hackernews,topic))
        jobs.append(POOL.submit(duckduckgo,topic))
        jobs.append(POOL.submit(wikipedia,topic))
    done,pending = cf.wait(jobs,timeout=budget)
    for job in pending:
        job.cancel()
    groups = []
    for job in reversed(jobs):
        if job in done and not job.exception() and job.result():
            groups.append(job.result()[:3])
    seen,output = set(),[]
    for i in range(3):
        for rows in groups:
            if len(rows)<=i:
                continue
            label,title,link,stamp = rows[i]
            key = title.strip().casefold()
            if not key or key in seen or len(link)>1800:
                continue
            seen.add(key)
            if stamp:
                label += dt.datetime.fromtimestamp(stamp,dt.timezone.utc).strftime(" · %d %b %H:%M UTC")
            output.append({"label":label,"title":title[:175],"url":link})
            if len(output)>=7:
                break
        if len(output)>=7:
            break
    return json.dumps(output,ensure_ascii=False)
