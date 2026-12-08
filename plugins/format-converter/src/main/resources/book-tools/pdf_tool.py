"""Local native PDF processing. Never flatten pages into a claimed semantic EPUB."""
import argparse
import json
import os
import re
import sys
import tempfile
import zlib
import unicodedata
from pathlib import Path

import pikepdf
from pypdf import PdfReader

RENDER_DPI = 300.0
TERMINAL_PUNCT = "。！？…”』」）】〉》"
PROGRESS_STEP = 1

# Deterministic OCR-text normalization (rule 1): only unambiguous, length-preserving
# conversions. Preserve links and leave context-dependent characters unchanged
# unless a known word determines their simplified form.
PUNCT_FULLWIDTH = {",": "，", ";": "；", "!": "！", "?": "？", ":": "："}
TRADITIONAL_SIMPLIFIED = {
    "愛": "爱", "礙": "碍", "罷": "罢", "擺": "摆",
    "敗": "败", "辦": "办", "幫": "帮", "寶": "宝",
    "報": "报", "幣": "币", "標": "标", "錶": "表",
    "別": "别", "賓": "宾", "補": "补", "財": "财",
    "殘": "残", "蠶": "蚕", "慘": "惨", "燦": "灿",
    "層": "层", "償": "偿", "腸": "肠", "廠": "厂",
    "車": "车", "徹": "彻", "塵": "尘", "陳": "陈",
    "稱": "称", "懲": "惩", "遲": "迟", "衝": "冲",
    "醜": "丑", "處": "处", "觸": "触", "辭": "辞",
    "聰": "聪", "從": "从", "叢": "丛", "湊": "凑",
    "竄": "窜", "達": "达", "帶": "带", "貸": "贷",
    "單": "单", "擔": "担", "膽": "胆", "彈": "弹",
    "當": "当", "黨": "党", "導": "导", "燈": "灯",
    "鄧": "邓", "敵": "敌", "遞": "递", "點": "点",
    "澱": "淀", "電": "电", "墊": "垫", "釣": "钓",
    "調": "调", "諜": "谍", "訂": "订", "東": "东",
    "動": "动", "棟": "栋", "鬥": "斗", "獨": "独",
    "噸": "吨", "頓": "顿", "奪": "夺", "墮": "堕",
    "鵝": "鹅", "額": "额", "惡": "恶", "兒": "儿",
    "爾": "尔", "發": "发", "髮": "发", "範": "范",
    "販": "贩", "紡": "纺", "飛": "飞", "廢": "废",
    "費": "费", "墳": "坟", "奮": "奋", "糞": "粪",
    "豐": "丰", "風": "风", "馮": "冯", "縫": "缝",
    "婦": "妇", "復": "复", "蝕": "蚀", "鈣": "钙",
    "幹": "干", "鋼": "钢", "岡": "冈", "崗": "岗",
    "個": "个", "給": "给", "鞏": "巩", "貢": "贡",
    "構": "构", "溝": "沟", "購": "购", "蠱": "蛊",
    "顧": "顾", "颳": "刮", "關": "关", "觀": "观",
    "館": "馆", "慣": "惯", "廣": "广", "歸": "归",
    "規": "规", "龜": "龟", "國": "国", "過": "过",
    "駭": "骇", "漢": "汉", "號": "号", "閡": "阂",
    "閱": "阅", "轟": "轰", "紅": "红", "後": "后",
    "鬍": "胡", "壺": "壶", "滬": "沪", "護": "护",
    "劃": "划", "壞": "坏", "歡": "欢", "環": "环",
    "還": "还", "緩": "缓", "換": "换", "喚": "唤",
    "瘓": "痪", "會": "会", "諱": "讳", "繪": "绘",
    "薈": "荟", "葷": "荤", "渾": "浑", "餛": "馄",
    "誨": "诲", "貨": "货", "禍": "祸", "擊": "击",
    "機": "机", "積": "积", "饑": "饥", "譏": "讥",
    "極": "极", "際": "际", "濟": "济", "計": "计",
    "記": "记", "紀": "纪", "繼": "继", "莢": "荚",
    "價": "价", "駕": "驾", "殲": "歼", "揀": "拣",
    "儉": "俭", "減": "减", "簡": "简", "薦": "荐",
    "濺": "溅", "漿": "浆", "槳": "桨", "獎": "奖",
    "講": "讲", "醬": "酱", "膠": "胶", "階": "阶",
    "節": "节", "潔": "洁", "結": "结", "滿": "满",
    "謹": "谨", "進": "进", "盡": "尽", "勁": "劲",
    "驚": "惊", "經": "经", "頸": "颈", "靜": "静",
    "鏡": "镜", "糾": "纠", "舊": "旧", "劇": "剧",
    "懼": "惧", "據": "据", "颶": "飓", "覺": "觉",
    "絕": "绝", "軍": "军", "駿": "骏", "開": "开",
    "凱": "凯", "顆": "颗", "殼": "壳", "課": "课",
    "墾": "垦", "懇": "恳", "摳": "抠", "庫": "库",
    "褲": "裤", "誇": "夸", "塊": "块", "寬": "宽",
    "虧": "亏", "窺": "窥", "饋": "馈", "擴": "扩",
    "闊": "阔", "蠟": "蜡", "臘": "腊", "來": "来",
    "蘭": "兰", "攔": "拦", "欄": "栏", "爛": "烂",
    "勞": "劳", "澇": "涝", "樂": "乐", "壘": "垒",
    "淚": "泪", "籬": "篱", "離": "离", "裏": "里",
    "裡": "里", "禮": "礼", "麗": "丽", "曆": "历",
    "歷": "历", "勵": "励", "聯": "联", "憐": "怜",
    "簾": "帘", "蓮": "莲", "練": "练", "糧": "粮",
    "兩": "两", "遼": "辽", "療": "疗", "獵": "猎",
    "臨": "临", "鄰": "邻", "鱗": "鳞", "靈": "灵",
    "嶺": "岭", "領": "领", "劉": "刘", "籠": "笼",
    "聾": "聋", "樓": "楼", "婁": "娄", "蘆": "芦",
    "盧": "卢", "爐": "炉", "陸": "陆", "錄": "录",
    "慮": "虑", "輪": "轮", "論": "论", "羅": "罗",
    "駱": "骆", "媽": "妈", "馬": "马", "罵": "骂",
    "買": "买", "賣": "卖", "麥": "麦", "脈": "脉",
    "貓": "猫", "貿": "贸", "黴": "霉", "們": "们",
    "夢": "梦", "廟": "庙", "滅": "灭", "憫": "悯",
    "鳴": "鸣", "銘": "铭", "謀": "谋", "畝": "亩",
    "納": "纳", "難": "难", "撓": "挠", "腦": "脑",
    "鬧": "闹", "釀": "酿", "鳥": "鸟", "聶": "聂",
    "擬": "拟", "紐": "纽", "濃": "浓", "農": "农",
    "瘧": "疟", "盤": "盘", "龐": "庞", "拋": "抛",
    "賠": "赔", "噴": "喷", "鵬": "鹏", "騙": "骗",
    "頻": "频", "貧": "贫", "憑": "凭",
    "評": "评", "潑": "泼", "撲": "扑", "鋪": "铺",
    "樸": "朴", "譜": "谱", "齊": "齐", "騎": "骑",
    "啟": "启", "氣": "气", "遷": "迁", "縑": "缣",
    "錢": "钱", "潛": "潜", "淺": "浅", "譴": "谴",
    "搶": "抢", "強": "强", "橋": "桥", "親": "亲",
    "輕": "轻", "傾": "倾", "請": "请", "慶": "庆",
    "瓊": "琼", "區": "区", "軀": "躯", "趨": "趋",
    "勸": "劝", "讓": "让", "擾": "扰", "繞": "绕",
    "熱": "热", "認": "认", "紉": "纫", "榮": "荣",
    "絨": "绒", "軟": "软", "銳": "锐", "閏": "闰",
    "潤": "润", "灑": "洒", "薩": "萨", "賽": "赛",
    "傘": "伞", "喪": "丧", "殺": "杀", "紗": "纱",
    "曬": "晒", "刪": "删", "陝": "陕", "贍": "赡",
    "設": "设", "紳": "绅", "審": "审", "腎": "肾",
    "滲": "渗", "聲": "声", "勝": "胜", "聖": "圣",
    "師": "师", "濕": "湿", "詩": "诗", "時": "时",
    "識": "识", "實": "实", "駛": "驶", "勢": "势",
    "飾": "饰", "試": "试", "視": "视", "適": "适",
    "壽": "寿", "獸": "兽", "書": "书", "屬": "属",
    "術": "术", "樹": "树", "帥": "帅", "雙": "双",
    "誰": "谁", "順": "顺", "說": "说", "碩": "硕",
    "絲": "丝", "鬆": "松", "訴": "诉", "雖": "虽",
    "隨": "随", "歲": "岁", "損": "损", "縮": "缩",
    "鎖": "锁", "態": "态", "談": "谈", "嘆": "叹",
    "湯": "汤", "燙": "烫", "濤": "涛", "討": "讨",
    "騰": "腾", "題": "题", "體": "体", "條": "条",
    "鐵": "铁", "聽": "听", "統": "统", "圖": "图",
    "塗": "涂", "團": "团", "蛻": "蜕", "灣": "湾",
    "萬": "万", "網": "网", "違": "违", "維": "维",
    "偉": "伟", "溫": "温", "聞": "闻", "問": "问",
    "穩": "稳", "務": "务", "霧": "雾", "誤": "误",
    "犧": "牺", "險": "险", "現": "现",
    "憲": "宪", "鄉": "乡", "詳": "详", "響": "响",
    "項": "项", "協": "协", "寫": "写", "謝": "谢",
    "興": "兴", "須": "须", "選": "选", "學": "学",
    "壓": "压", "鴨": "鸭", "啞": "哑", "亞": "亚",
    "嚴": "严", "鹽": "盐", "顏": "颜", "閻": "阎",
    "驗": "验", "陽": "阳", "養": "养", "樣": "样",
    "爺": "爷", "業": "业", "醫": "医", "億": "亿",
    "憶": "忆", "藝": "艺", "譯": "译", "議": "议",
    "陰": "阴", "隱": "隐", "應": "应", "擁": "拥",
    "湧": "涌", "憂": "忧", "優": "优", "郵": "邮",
    "猶": "犹", "遊": "游", "輿": "舆", "漁": "渔",
    "與": "与", "嶼": "屿", "語": "语", "鬱": "郁",
    "園": "园", "員": "员", "圓": "圆", "緣": "缘",
    "遠": "远", "願": "愿", "約": "约", "躍": "跃",
    "雲": "云", "運": "运", "雜": "杂", "災": "灾",
    "載": "载", "暫": "暂", "讚": "赞", "臟": "脏",
    "鑿": "凿", "棗": "枣", "責": "责", "齋": "斋",
    "債": "债", "戰": "战", "張": "张",
    "漲": "涨", "貞": "贞", "針": "针", "偵": "侦",
    "診": "诊", "鎮": "镇", "陣": "阵", "掙": "挣",
    "爭": "争", "幀": "帧", "鄭": "郑", "證": "证",
    "織": "织", "職": "职", "執": "执", "紙": "纸",
    "誌": "志", "擲": "掷", "幟": "帜", "質": "质",
    "鐘": "钟", "眾": "众", "晝": "昼",
    "豬": "猪", "築": "筑", "鑄": "铸", "專": "专",
    "莊": "庄", "裝": "装", "壯": "壮", "狀": "状",
    "準": "准", "資": "资", "漬": "渍", "蹤": "踪",
    "綜": "综", "總": "总", "縱": "纵", "鄒": "邹",
    "組": "组", "鑽": "钻", "嘸": "呒", "無": "无",
    "話": "话", "見": "见", "細": "细", "為": "为",
    "門": "门", "頭": "头", "沒": "没",
    "這": "这", "對": "对", "種": "种", "邊": "边",
    "錯": "错", "顯": "显",
}

# 常用映射补齐（2026-11-23 收口轮）：只补简体唯一对应的标准一对（含用户点名的
# 負測長筆變）；「帳」类上下文字仍走 TRADITIONAL_WORDS，鍾/線/於/餘/藉/徵/乾 等
# 合并歧义或身份敏感字、以及 掛/訪 等异体台湾用字继续不进单字表，网址内字符照旧原样。
# 复核撤回（2026-11-23）：麼/蘋 撤出单字表——麼 见「幺麼小丑」、蘋 见「採蘋」，身份与
# 词形相关，仅按明确词形（什麼/怎麼/這麼/那麼/多麼/蘋果）在词表转换，单字保留原样。
SUPPLEMENT_TRADITIONAL_SIMPLIFIED = {
    "嗎": "吗", "變": "变", "長": "长", "筆": "笔",
    "測": "测", "負": "负", "幾": "几", "內": "内",
    "間": "间", "產": "产", "場": "场",
    "戲": "戏", "孫": "孙", "漸": "渐", "舉": "举",
    "匯": "汇", "檔": "档", "側": "侧", "齒": "齿",
    "槍": "枪", "楊": "杨", "葉": "叶",
    "華": "华", "趙": "赵", "蔣": "蒋", "呂": "吕",
    "衛": "卫", "龍": "龙", "訊": "讯", "髒": "脏",
    "閉": "闭", "飯": "饭", "藥": "药", "監": "监",
    "盜": "盗", "臺": "台", "誠": "诚", "該": "该",
    "詞": "词", "許": "许", "訓": "训", "讀": "读",
    "賬": "账", "賺": "赚", "贈": "赠", "較": "较",
    "輝": "辉", "輸": "输", "連": "连", "週": "周",
    "遙": "遥", "遺": "遗", "釋": "释", "銀": "银",
    "碼": "码", "頂": "顶", "預": "预", "備": "备",
    "競": "竞", "簽": "签", "級": "级", "純": "纯",
    "終": "终", "綠": "绿", "緊": "紧", "緒": "绪",
    "編": "编", "縣": "县", "續": "续", "纏": "缠",
    "罰": "罚", "義": "义", "習": "习", "獲": "获",
    "確": "确", "窮": "穷", "況": "况", "決": "决",
    "數": "数", "權": "权", "營": "营", "圍": "围",
    "戶": "户", "隊": "队", "艱": "艰", "魯": "鲁",
    "鮮": "鲜", "製": "制", "複": "复", "類": "类",
    "煩": "烦", "惱": "恼", "憤": "愤", "懷": "怀",
    "煙": "烟", "燒": "烧", "飲": "饮", "膚": "肤",
    "蓋": "盖", "虛": "虚", "黃": "黄", "贏": "赢",
    "傳": "传", "儀": "仪", "儘": "尽", "鳳": "凤",
    "齡": "龄", "斷": "断", "係": "系", "傷": "伤",
    "冊": "册",
}
TRADITIONAL_SIMPLIFIED.update(SUPPLEMENT_TRADITIONAL_SIMPLIFIED)

TRADITIONAL_WORDS = {"帳篷": "帐篷", "蚊帳": "蚊帐", "帳單": "账单", "記帳": "记账",
                     "什麼": "什么", "怎麼": "怎么", "這麼": "这么", "那麼": "那么",
                     "多麼": "多么", "蘋果": "苹果"}
# In running Chinese text, whitespace, quotes and sentence punctuation delimit links.
# 网址边界（2026-11-23 复核收口）：空格、引号、括号与全角句读是硬定界；半角 , ; ! 属于
# 合法地址字符（查询值含逗号、路径含分号叹号都必须保留）。网址紧贴半角标点且无法判断
# 边界时优先保留字符——宁可后文少归一化，也不把半角句读改写进地址。
URL_TEXT = r'(?:https?://|www\.)[^\s<>"“”‘’「」『』〈〉《》（）【】，。！？；：、]+'
URL_OR_TRADITIONAL_WORD = re.compile(
    f"(?P<url>{URL_TEXT})|{'|'.join(TRADITIONAL_WORDS)}", re.IGNORECASE
)


def log(message):
    print(message, file=sys.stderr, flush=True)


def _is_cjk(char):
    return "㐀" <= char <= "鿿" or "豈" <= char <= "﫿"


def normalize_line(text):
    """Idempotent, length-preserving normalization for one OCR line.

    Returns (normalized_text, punct_changes, trad_changes). Half-width punctuation
    is widened only next to CJK text. Links and numeric separators are preserved."""
    if not text:
        return text, 0, 0
    chars = list(text)
    punct_changes = 0
    trad_changes = 0
    link_positions = set()
    for match in URL_OR_TRADITIONAL_WORD.finditer(text):
        start, end = match.span()
        if match.lastgroup == "url":
            link_positions.update(range(start, end))
        else:
            word = match.group()
            replacement = TRADITIONAL_WORDS[word]
            chars[start:end] = replacement
            trad_changes += sum(before != after for before, after in zip(word, replacement))
    for index, char in enumerate(chars):
        if index in link_positions:
            continue
        replacement = TRADITIONAL_SIMPLIFIED.get(char)
        if replacement is not None:
            chars[index] = replacement
            trad_changes += 1
            continue
        target = PUNCT_FULLWIDTH.get(char)
        if target is None:
            continue
        previous = chars[index - 1] if index else ""
        following = chars[index + 1] if index + 1 < len(chars) else ""
        if char == ":":
            if not _is_cjk(previous) or following == "/":
                continue
        else:
            if not (_is_cjk(previous) or _is_cjk(following)):
                continue
            if previous.isdigit() and following.isdigit():
                continue
        chars[index] = target
        punct_changes += 1
    return "".join(chars), punct_changes, trad_changes


def normalize_ocr_lines(page_lines):
    """Normalize every OCR line in place; returns (punct_changes, trad_changes)."""
    punct_changes = 0
    trad_changes = 0
    for _, (_, _, lines) in page_lines.items():
        for line in lines:
            text, punct, trad = normalize_line(line["text"])
            line["text"] = text
            punct_changes += punct
            trad_changes += trad
    return punct_changes, trad_changes


def low_confidence_pages(page_lines, char_threshold=20, line_score=0.70):
    """Pages carrying at least `char_threshold` characters on low-confidence lines."""
    pages = []
    for number, (_, _, lines) in page_lines.items():
        low_chars = sum(len(line["text"]) for line in lines if line["score"] < line_score)
        if low_chars >= char_threshold:
            pages.append(number)
    return sorted(pages)


def detect_textless_pages(reader):
    return [index + 1 for index, page in enumerate(reader.pages) if not (page.extract_text() or "").strip()]


def confirmed_blank_pages(source, page_numbers):
    if not page_numbers:
        return set()
    import pypdfium2 as pdfium

    document = pdfium.PdfDocument(str(source))
    try:
        blank = set()
        for number in page_numbers:
            image = document[number - 1].render(scale=2).to_pil().convert("L")
            # Leave any visible marks beyond isolated scanner speckles for review.
            if sum(image.histogram()[:245]) < image.width * image.height * 0.0002:
                blank.add(number)
        return blank
    finally:
        document.close()


def rapidocr_engine(language):
    from rapidocr import RapidOCR

    lang = {"chi_sim+eng": "ch", "chi_tra+eng": "chinese_cht", "eng": "en"}.get(language, "ch")
    return RapidOCR(params={"Rec.lang_type": lang})


def run_rapidocr(source, ocr_pages, language):
    """Returns {page_number: (width_pt, height_pt, [line dicts])}; line coords are 300dpi pixels."""
    import pypdfium2 as pdfium

    ocr = rapidocr_engine(language)
    scale = RENDER_DPI / 72.0
    page_lines = {}
    document = pdfium.PdfDocument(str(source))
    try:
        total = len(ocr_pages)
        if total > 0:
            log(f"OCR进度 0/{total}")
        for done, number in enumerate(ocr_pages, start=1):
            page = document[number - 1]
            width_pt, height_pt = page.get_size()
            image = page.render(scale=scale).to_pil().convert("RGB")
            result = ocr(image)
            lines = []
            if result is not None and result.boxes is not None:
                for text, box, score in zip(result.txts, result.boxes, result.scores or []):
                    text = (text or "").strip()
                    if not text:
                        continue
                    xs = [point[0] for point in box]
                    ys = [point[1] for point in box]
                    lines.append({"text": text, "score": float(score or 0.0),
                                  "x": min(xs), "y": min(ys), "w": max(xs) - min(xs), "h": max(ys) - min(ys)})
            if lines:
                page_lines[number] = (width_pt, height_pt, lines)
            if done % PROGRESS_STEP == 0 or done == total:
                log(f"OCR进度 {done}/{total}")
    finally:
        document.close()
    return page_lines


def rejoin_paragraphs(lines):
    """Merge hard line breaks that split one sentence; paragraph breaks stay where the
    previous line ends with terminal punctuation or the next line is indentation-started."""
    if not lines:
        return ""
    body_left = min(line["x"] for line in lines)
    indent_px = 40.0  # ≈2 full-width characters at 300dpi printing size.
    paragraphs = []
    buffer = ""

    def flush():
        nonlocal buffer
        if buffer:
            paragraphs.append(buffer)
        buffer = ""

    for line in lines:
        text = line["text"]
        if re.fullmatch(r"[-—–\d\s]{1,8}", text):
            flush()
            paragraphs.append(text)
            continue
        starts_paragraph = not buffer or buffer[-1] in TERMINAL_PUNCT or (line["x"] - body_left) > indent_px
        if starts_paragraph:
            flush()
        buffer += text
    flush()
    return "\n".join(paragraphs)


def pin_overlay_name(page, random_name, index):
    """pikepdf 的 add_overlay 用随机资源名（Name.random）挂载文字层，导致同一输入
    两次产出的可搜索 PDF 字节不同；恢复重读要求按源件重建出逐字节一致的受管包，
    因此这里把随机名固定为确定性名称（保持 add_overlay 的变换语义不变）。"""
    fixed = f"/UMCOvl{index}"
    suffix = 1
    while fixed in page.resources.XObject:
        suffix += 1
        fixed = f"/UMCOvl{index}-{suffix}"
    fixed_name = pikepdf.Name(fixed)
    page.resources.XObject[fixed_name] = page.resources.XObject[random_name]
    del page.resources.XObject[random_name]
    contents = page.obj.Contents
    streams = [contents] if not isinstance(contents, pikepdf.Array) else list(contents)
    old_token = str(random_name).encode()
    new_token = str(fixed_name).encode()
    for stream in streams:
        data = stream.read_bytes()
        if old_token in data:
            # Stream.write 要求按给定 filter 传入已编码数据：先自行压缩（zlib 确定）。
            stream.write(zlib.compress(data.replace(old_token, new_token)), filter=pikepdf.Name.FlateDecode)


def build_overlay(source, page_lines, font_path, warnings):
    """Invisible sandwich text layer: fpdf2 pages aligned 1:1 with the source document."""
    from fpdf import FPDF
    from fpdf.enums import TextMode

    if not font_path or not Path(font_path).is_file():
        warnings.append("缺少中文字体文件，已识别文字仅存入正文，未生成可搜索文字层")
        return None
    sizes = [(float(page.mediabox.width), float(page.mediabox.height)) for page in PdfReader(source).pages]
    pdf = FPDF(unit="pt")
    pdf.add_font("cmsocr", "", font_path)
    pixel_to_pt = 72.0 / RENDER_DPI
    for index, (width_pt, height_pt) in enumerate(sizes, start=1):
        pdf.add_page(format=(width_pt, height_pt))
        lines = page_lines.get(index, (0, 0, []))[2]
        if not lines:
            continue
        pdf.set_font("cmsocr")
        pdf.text_mode = TextMode.INVISIBLE
        for line in lines:
            size = max(4.0, line["h"] * pixel_to_pt * 0.9)
            pdf.set_font_size(size)
            pdf.text(line["x"] * pixel_to_pt, height_pt - line["y"] * pixel_to_pt + size * 0.85, line["text"])
    overlay = Path(tempfile.mkdtemp(prefix="pdf-overlay-")) / "overlay.pdf"
    pdf.output(overlay)
    return overlay


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--text", type=Path)
    parser.add_argument("--metadata", type=Path)
    parser.add_argument("--ocr-language", choices=["chi_sim+eng", "chi_tra+eng", "eng"], default="chi_sim+eng")
    parser.add_argument("--ocr-mode", choices=["auto", "preserve"], default="auto")
    parser.add_argument("--ocr-engine", choices=["rapidocr", "surya"], default="rapidocr")
    parser.add_argument("--export-metadata", type=Path)
    args = parser.parse_args()
    with pikepdf.open(args.source) as original:
        if original.is_encrypted:
            return 12
        info = {key: str(value) for key, value in original.docinfo.items() if isinstance(value, pikepdf.String)}
        if "/Language" not in info and isinstance(original.Root.get("/Lang"), pikepdf.String):
            info["/Language"] = str(original.Root["/Lang"])
        original_xmp = dict(original.open_metadata(set_pikepdf_as_editor=False))
    ocr_pages = []
    ocr_page_text = {}
    page_lines = {}
    blank_pages = set()
    warnings = []
    if args.text and args.ocr_mode == "auto":
        ocr_pages = detect_textless_pages(PdfReader(args.source))
    if ocr_pages:
        log(f"检测到{len(ocr_pages)}页无内嵌文字，开始OCR（引擎 {args.ocr_engine}）")
        try:
            import rapidocr  # noqa: F401
            import pypdfium2  # noqa: F401
        except ImportError as unavailable:
            warnings.append(f"OCR组件不可用（{unavailable.name}），已保留原页和已有文字")
        else:
            if args.ocr_engine == "surya":
                warnings.append("Surya引擎尚未接入本管线，已按默认RapidOCR引擎识别")
            page_lines = run_rapidocr(args.source, ocr_pages, args.ocr_language)
            blank_pages = confirmed_blank_pages(args.source, set(ocr_pages) - page_lines.keys())
            # Deterministic normalization before rejoin and overlay so both artifacts
            # carry identical text; embedded-text pages are left verbatim.
            punct_changes, trad_changes = normalize_ocr_lines(page_lines)
            if punct_changes or trad_changes:
                warnings.append(f"OCR文字已归一化：半角标点转全角{punct_changes}处、繁体转简体{trad_changes}处")
            suspect_pages = low_confidence_pages(page_lines)
            if suspect_pages:
                page_labels = "、".join(map(str, suspect_pages[:20]))
                if len(suspect_pages) > 20:
                    page_labels += "等"
                warnings.append(f"{len(suspect_pages)}页识别置信度偏低（第{page_labels}页），该处文字可能有漏行或乱码，建议人工抽查")
            for number, (_, _, lines) in page_lines.items():
                ocr_page_text[number] = rejoin_paragraphs(lines)
    with pikepdf.open(args.source) as pdf:
        overlay_doc = None
        try:
            if page_lines and args.text:
                overlay = build_overlay(args.source, page_lines, os.environ.get("CMS_PDF_FONT"), warnings)
                if overlay is not None:
                    overlay_doc = pikepdf.open(overlay)
                    for index, page in enumerate(pdf.pages, start=1):
                        if index in page_lines:
                            pin_overlay_name(page, page.add_overlay(overlay_doc.pages[index - 1]), index)
            # Restore source dates instead of allowing OCR execution time to create a new edition.
            for key in ["/CreationDate", "/ModDate"]:
                if key in info:
                    pdf.docinfo[key] = info[key]
                elif key in pdf.docinfo:
                    del pdf.docinfo[key]
            with pdf.open_metadata(set_pikepdf_as_editor=False, update_docinfo=False) as xmp:
                for key in ["xmp:CreateDate", "xmp:ModifyDate", "xmp:MetadataDate"]:
                    if key in original_xmp:
                        xmp[key] = original_xmp[key]
                    elif key in xmp:
                        del xmp[key]
                if args.export_metadata:
                    values = json.loads(args.export_metadata.read_text(encoding="utf-8"))
                    for field, key in {"title": "/Title", "author": "/Author", "summary": "/Subject", "publisher": "/Publisher",
                                       "language": "/Language", "publishedDate": "/PublishedDate", "isbn": "/ISBN", "translator": "/Translator"}.items():
                        value = values[field]
                        if value:
                            pdf.docinfo[key] = value
                        elif key in pdf.docinfo:
                            del pdf.docinfo[key]
                    if values["language"]:
                        pdf.Root["/Lang"] = values["language"]
                    elif "/Lang" in pdf.Root:
                        del pdf.Root["/Lang"]
                    for field, key, sequence in [("title", "dc:title", False), ("author", "dc:creator", True),
                                                ("summary", "dc:description", False), ("publisher", "dc:publisher", True),
                                                ("language", "dc:language", True), ("publishedDate", "dc:date", True)]:
                        value = values[field]
                        if value:
                            xmp[key] = [value] if sequence else value
                        elif key in xmp:
                            del xmp[key]
            if "/ID" in pdf.trailer:
                del pdf.trailer["/ID"]
            pdf.save(args.output, deterministic_id=True)
        finally:
            if overlay_doc is not None:
                overlay_path = Path(overlay_doc.filename)
                overlay_doc.close()
                overlay_path.unlink()
                overlay_path.parent.rmdir()

    if args.text:
        result = PdfReader(args.output)
        page_texts = []
        for index in range(len(result.pages)):
            number = index + 1
            if number in ocr_page_text:
                page_texts.append(ocr_page_text[number])
            else:
                page_texts.append(result.pages[index].extract_text() or "")
        if blank_pages:
            page_labels = "、".join(map(str, sorted(blank_pages)[:20])) + ("等" if len(blank_pages) > 20 else "")
            warnings.append(f"OCR空白页：{len(blank_pages)}页（第{page_labels}页），原页已保留")
        unread_pages = [index + 1 for index, value in enumerate(page_texts) if not value.strip()]
        needs_review = sorted(set(unread_pages) - blank_pages)
        if needs_review:
            page_labels = "、".join(map(str, needs_review[:20]))
            if len(needs_review) > 20:
                page_labels += "等"
            warnings.append(f"{len(needs_review)}页未提取到文字（第{page_labels}页），原页已保留；请核对是插图还是漏识")
        text = "\n\n".join(page_texts)
        # Some PDF fonts map ordinary Chinese glyphs to equivalent Kangxi radicals.
        text = "".join(unicodedata.normalize("NFKC", char) if 0x2F00 <= ord(char) <= 0x2FD5 else char for char in text)
        if len(text.encode("utf-8")) > 64 * 1024 * 1024:
            raise ValueError("PDF text exceeds the managed limit")
        args.text.write_text(text, encoding="utf-8")
        args.metadata.write_text(json.dumps({"title": info.get("/Title"), "author": info.get("/Author"), "summary": info.get("/Subject"),
                                             "publisher": info.get("/Publisher"), "language": info.get("/Language"), "publishedDate": info.get("/PublishedDate"),
                                             "isbn": info.get("/ISBN"), "translator": info.get("/Translator"),
                                             "pages": len(result.pages),
                                             "ocrPages": len(ocr_page_text),
                                             "unreadPages": unread_pages, "warnings": warnings}, ensure_ascii=False), encoding="utf-8")
    return 0


if __name__ == "__main__":
    try:
        code = main()
    except pikepdf.PasswordError:
        code = 12
    raise SystemExit(code)
