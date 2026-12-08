import importlib.util
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import pikepdf
from pypdf import PdfReader

spec = importlib.util.spec_from_file_location("pdf_tool", Path(__file__).parents[2] / "main/resources/book-tools/pdf_tool.py")
pdf_tool = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pdf_tool)


class PdfReadBoundaryTest(unittest.TestCase):
    def setUp(self):
        self.workspace = tempfile.TemporaryDirectory()
        self.addCleanup(self.workspace.cleanup)
        self.root = Path(self.workspace.name)
        self.source = self.root / "source.pdf"
        with pikepdf.new() as pdf:
            page = pdf.add_blank_page()
            page.obj.Resources = pikepdf.Dictionary(Font=pikepdf.Dictionary(F1=pikepdf.Dictionary(
                Type=pikepdf.Name.Font, Subtype=pikepdf.Name.Type1, BaseFont=pikepdf.Name.Helvetica)))
            page.obj.Contents = pdf.make_stream(
                b"BT /F1 16 Tf 20 200 Td (Native text survives) Tj 20 180 Td (Raw 12,000 stays) Tj ET")
            pdf.add_blank_page()
            pdf.add_blank_page()
            pdf.save(self.source)
        self.original = self.source.read_bytes()
        self.output = self.root / "output.pdf"
        self.text = self.root / "text.txt"
        self.metadata = self.root / "metadata.json"
        self.arguments = ["pdf_tool", str(self.source), str(self.output), "--text", str(self.text), "--metadata", str(self.metadata)]

    def test_preserve_does_not_invoke_ocr_and_reports_exact_unread_pages(self):
        with patch.object(pdf_tool, "run_rapidocr", side_effect=AssertionError("OCR must not run")), \
                patch.object(sys, "argv", self.arguments + ["--ocr-mode", "preserve"]):
            self.assertEqual(0, pdf_tool.main())
        metadata = json.loads(self.metadata.read_text())
        self.assertEqual([2, 3], metadata["unreadPages"])
        self.assertEqual(0, metadata["ocrPages"])
        self.assertEqual(3, len(PdfReader(self.output).pages))
        self.assertIn("Native text survives", self.text.read_text())
        self.assertEqual(self.original, self.source.read_bytes())

    def test_missing_rapidocr_module_keeps_valid_pdf_and_native_text(self):
        with patch.dict(sys.modules, {"rapidocr": None}), patch.object(sys, "argv", self.arguments):
            self.assertEqual(0, pdf_tool.main())
        metadata = json.loads(self.metadata.read_text())
        self.assertIn("OCR组件不可用（rapidocr）", metadata["warnings"][0])
        self.assertEqual([2, 3], metadata["unreadPages"])
        self.assertEqual(3, len(PdfReader(self.output).pages))
        self.assertIn("Native text survives", self.text.read_text())
        self.assertEqual(self.original, self.source.read_bytes())

    def test_partial_ocr_joins_lines_and_reports_only_unread_pages(self):
        lines = [
            {"text": "第一句没有写完就折行了", "score": 0.99, "x": 100.0, "y": 50.0, "w": 400.0, "h": 20.0},
            {"text": "第二句在这里结束。", "score": 0.99, "x": 100.0, "y": 80.0, "w": 400.0, "h": 20.0},
        ]
        with patch.object(pdf_tool, "run_rapidocr", return_value={2: (612.0, 792.0, lines)}), \
                patch.dict("os.environ", {"CMS_PDF_FONT": ""}), patch.object(sys, "argv", self.arguments):
            self.assertEqual(0, pdf_tool.main())
        metadata = json.loads(self.metadata.read_text())
        self.assertIn("缺少中文字体文件", metadata["warnings"][0])
        self.assertEqual([3], metadata["unreadPages"])
        self.assertIn("OCR空白页：1页（第3页），原页已保留", metadata["warnings"])
        self.assertFalse(any("未提取到文字" in note for note in metadata["warnings"]))
        self.assertEqual(1, metadata["ocrPages"])
        self.assertIn("第一句没有写完就折行了第二句在这里结束。", self.text.read_text())
        self.assertEqual(3, len(PdfReader(self.output).pages))
        self.assertIn("Native text survives", self.text.read_text())
        self.assertEqual(self.original, self.source.read_bytes())

    def test_rejoin_paragraphs_keeps_sentence_continuations_and_structural_breaks(self):
        lines = [
            {"text": "这一句跨行", "score": 1.0, "x": 100.0, "y": 50.0, "w": 300.0, "h": 20.0},
            {"text": "在后一行结束。", "score": 1.0, "x": 100.0, "y": 80.0, "w": 300.0, "h": 20.0},
            {"text": "新段落顶格缩进开头", "score": 1.0, "x": 190.0, "y": 110.0, "w": 300.0, "h": 20.0},
            {"text": "246", "score": 1.0, "x": 100.0, "y": 900.0, "w": 30.0, "h": 18.0},
        ]
        self.assertEqual("这一句跨行在后一行结束。\n新段落顶格缩进开头\n246", pdf_tool.rejoin_paragraphs(lines))

    def test_cancellation_is_not_recovered_as_ocr_failure(self):
        with patch.object(pdf_tool, "run_rapidocr", side_effect=KeyboardInterrupt), \
                patch.dict("os.environ", {"CMS_PDF_FONT": ""}), patch.object(sys, "argv", self.arguments):
            with self.assertRaises(KeyboardInterrupt):
                pdf_tool.main()
        self.assertFalse(self.output.exists())

    def test_run_rapidocr_emits_page_level_progress_from_zero_to_total(self):
        class FakeImage:
            def convert(self, mode):
                return self

        class FakeRendered:
            def to_pil(self):
                return FakeImage()

        class FakePage:
            def get_size(self):
                return (612.0, 792.0)

            def render(self, scale):
                return FakeRendered()

        class FakeDoc:
            def __init__(self, path):
                self.closed = False

            def __getitem__(self, idx):
                return FakePage()

            def close(self):
                self.closed = True

        class FakeOcrResult:
            txts = ["识别正文"]
            boxes = [[[10.0, 20.0], [110.0, 20.0], [110.0, 40.0], [10.0, 40.0]]]
            scores = [0.98]

        fake_pdfium = type("FakePdfium", (), {"PdfDocument": FakeDoc})
        logged = []
        with patch.dict(sys.modules, {"pypdfium2": fake_pdfium}), \
                patch.object(pdf_tool, "rapidocr_engine", return_value=lambda img: FakeOcrResult()), \
                patch.object(pdf_tool, "log", side_effect=logged.append):
            page_lines = pdf_tool.run_rapidocr(self.source, [2, 3], "chi_sim+eng")
        self.assertEqual([2, 3], sorted(page_lines.keys()))
        self.assertEqual(["OCR进度 0/2", "OCR进度 1/2", "OCR进度 2/2"], logged)

    def test_overlay_sandwich_text_layer_is_searchable(self):
        font = os.environ.get("CMS_PDF_FONT", "")
        if not font or not Path(font).is_file():
            self.skipTest("需要 CMS_PDF_FONT 指向真实中文字体")
        lines = [{"text": "识别出的可搜索文字。", "score": 0.99, "x": 72.0, "y": 60.0, "w": 200.0, "h": 20.0}]
        with patch.object(pdf_tool, "run_rapidocr", return_value={2: (612.0, 792.0, lines)}), \
                patch.object(sys, "argv", self.arguments):
            self.assertEqual(0, pdf_tool.main())
        metadata = json.loads(self.metadata.read_text())
        self.assertEqual(1, metadata["ocrPages"])
        extracted = PdfReader(self.output).pages[1].extract_text() or ""
        self.assertIn("识别出的可搜索文字", extracted.replace(" ", ""))
        self.assertIn("识别出的可搜索文字", self.text.read_text())
        self.assertEqual(self.original, self.source.read_bytes())


class NormalizeLineTest(unittest.TestCase):
    def test_fullwidth_punctuation_with_cjk_neighbours(self):
        text, punct, trad = pdf_tool.normalize_line("他說:你好,朋友!快來。")
        self.assertEqual("他说：你好，朋友！快来。", text)
        self.assertEqual(3, punct)
        self.assertEqual(2, trad)

    def test_english_urls_and_numbers_stay_half_width(self):
        text, punct, trad = pdf_tool.normalize_line("Visit https://example.com/a?b=1, then 12:30, 3,000 more.")
        self.assertEqual("Visit https://example.com/a?b=1, then 12:30, 3,000 more.", text)
        self.assertEqual(0, punct)
        self.assertEqual(0, trad)

    def test_chinese_urls_are_not_normalized(self):
        link = "https://例子.测试/圖書館:卷?分類=歷史&標籤=小說#附錄"
        raw = f"請看{link}，快來! 或訪問WWW.example.org/圖書?分類=歷史"
        expected = f"请看{link}，快来！ 或訪问WWW.example.org/圖書?分類=歷史"
        self.assertEqual(expected, pdf_tool.normalize_line(raw)[0])
        self.assertEqual((expected, 0, 0), pdf_tool.normalize_line(expected))

    def test_bracketed_url_keeps_address_and_normalizes_following_text(self):
        link = "www.example.net/線上"
        raw = f"备用入口（{link}）开放至月底,需登记。"
        expected = f"备用入口（{link}）开放至月底，需登记。"
        self.assertEqual(expected, pdf_tool.normalize_line(raw)[0])
        self.assertEqual((expected, 0, 0), pdf_tool.normalize_line(expected))

    def test_url_keeps_half_width_punctuation_inside_address(self):
        # 网址内的 , ; ! 必须保留：查询值含逗号、路径含分号叹号都不允许被改写或截断。
        raw = "請看https://example.com/q?k=甲,乙的清單"
        self.assertEqual("请看https://example.com/q?k=甲,乙的清單", pdf_tool.normalize_line(raw)[0])
        raw = "（https://example.com/p;路!徑）關閉"
        self.assertEqual("（https://example.com/p;路!徑）关闭", pdf_tool.normalize_line(raw)[0])
        raw = "\"https://example.com/a,b\"後面,需登記!"
        self.assertEqual("\"https://example.com/a,b\"后面，需登记！", pdf_tool.normalize_line(raw)[0])

    def test_url_glued_half_width_punctuation_prefers_preserving_address(self):
        # 紧贴半角标点且无法判断边界时优先保留字符：后文随之保持原样，
        # 宁可少归一化也不把半角句读改写进地址。
        raw = "手冊詳見https://zh.example.org/圖書#附錄,週末截止。"
        self.assertEqual("手册详见https://zh.example.org/圖書#附錄,週末截止。", pdf_tool.normalize_line(raw)[0])

    def test_mo_and_pin_convert_only_with_explicit_word_forms(self):
        # 麼/蘋 撤出单字表：幺麼小丑、採蘋保留原字；仅明确词形（什麼/怎麼/這麼/那麼/
        # 多麼/蘋果）按词表转换。
        self.assertEqual("幺麼小丑作亂", pdf_tool.normalize_line("幺麼小丑作亂")[0])
        self.assertEqual("採蘋於南澗", pdf_tool.normalize_line("採蘋於南澗")[0])
        self.assertNotIn("麼", pdf_tool.TRADITIONAL_SIMPLIFIED)
        self.assertNotIn("蘋", pdf_tool.TRADITIONAL_SIMPLIFIED)
        raw = "你說什麼?怎麼辦,這麼好,那麼美,多麼快!蘋果園裏"
        self.assertEqual("你说什么？怎么办，这么好，那么美，多么快！苹果园里",
                         pdf_tool.normalize_line(raw)[0])

    def test_contextual_characters_are_not_guessed(self):
        raw = "搭帳篷、掛蚊帳、看帳單、記帳。鍾先生聽鐘，線先生姓線。"
        expected = "搭帐篷、掛蚊帐、看账单、记账。鍾先生听钟，線先生姓線。"
        self.assertEqual(expected, pdf_tool.normalize_line(raw)[0])
        self.assertEqual((expected, 0, 0), pdf_tool.normalize_line(expected))

    def test_digits_around_cjk_keep_separators(self):
        text, punct, trad = pdf_tool.normalize_line("价格是12,000元,合计为25,000元")
        self.assertEqual("价格是12,000元，合计为25,000元", text)
        self.assertEqual(1, punct)

    def test_supplement_pairs_convert_in_context_and_are_idempotent(self):
        # 补齐轮（2026-11-23，含用户点名 負測長筆變）：每对在邻接 CJK 语境成简，
        # 且简体结果再归一化不变（幂等），单字成简不受词形表干扰。
        for trad, simp in pdf_tool.SUPPLEMENT_TRADITIONAL_SIMPLIFIED.items():
            self.assertEqual(simp + "字", pdf_tool.normalize_line(trad + "字")[0])
            self.assertEqual("前" + simp + "后", pdf_tool.normalize_line("前" + trad + "後")[0])
        self.assertEqual("什么", pdf_tool.normalize_line("什麼")[0])
        sentence = "負責測試的長篇筆記記錄了變化,幾位內部名額沒了,她說什麼?"
        self.assertEqual(
            "负责测试的长篇笔记记录了变化，几位内部名额没了，她说什么？",
            pdf_tool.normalize_line(sentence)[0],
        )

    def test_identity_sensitive_chars_stay_verbatim_after_supplement(self):
        # 补齐轮不收：合并歧义或身份敏感字（鍾線於餘）、异体台湾用字（掛訪）、
        # 词形上下文字（帳走词表）。「間」属本轮新补，需确认误伤面为零。
        raw = "鍾線於餘掛訪 乾隆年間特徵藉口 記帳"
        self.assertEqual("鍾線於餘掛訪 乾隆年间特徵藉口 记账", pdf_tool.normalize_line(raw)[0])

    def test_traditional_variants_convert_one_to_one(self):
        text, punct, trad = pdf_tool.normalize_line("圖書館裏有一口鐘")
        self.assertEqual("图书馆里有一口钟", text)
        self.assertEqual(5, trad)

    def test_ambiguous_classical_pairs_stay_verbatim(self):
        for word in ("著作", "著名", "藉口", "特徵", "乾隆"):
            text, punct, trad = pdf_tool.normalize_line(word)
            self.assertEqual(word, text)
            self.assertEqual((0, 0), (punct, trad))

    def test_normalization_is_idempotent(self):
        first, punct, trad = pdf_tool.normalize_line("他說:你好,朋友!快來。")
        second, punct_again, trad_again = pdf_tool.normalize_line(first)
        self.assertEqual(first, second)
        self.assertEqual((0, 0), (punct_again, trad_again))


class QualityDetectionTest(unittest.TestCase):
    def test_flags_only_pages_dense_with_low_confidence_text(self):
        page_lines = {
            1: (612.0, 792.0, [{"text": "一" * 25, "score": 0.5, "x": 1.0, "y": 1.0, "w": 2.0, "h": 3.0}]),
            2: (612.0, 792.0, [{"text": "一" * 10, "score": 0.5, "x": 1.0, "y": 1.0, "w": 2.0, "h": 3.0}]),
            3: (612.0, 792.0, [{"text": "一" * 25, "score": 0.99, "x": 1.0, "y": 1.0, "w": 2.0, "h": 3.0}]),
        }
        self.assertEqual([1], pdf_tool.low_confidence_pages(page_lines))

    def test_part_title_pages_are_not_flagged(self):
        page_lines = {7: (612.0, 792.0, [{"text": "第一部 灵魂初悸", "score": 0.99, "x": 1.0, "y": 1.0, "w": 2.0, "h": 3.0}])}
        self.assertEqual([], pdf_tool.low_confidence_pages(page_lines))


class NormalizationEndToEndTest(unittest.TestCase):
    def setUp(self):
        self.workspace = tempfile.TemporaryDirectory()
        self.addCleanup(self.workspace.cleanup)
        self.root = Path(self.workspace.name)
        self.source = self.root / "source.pdf"
        with pikepdf.new() as pdf:
            page = pdf.add_blank_page()
            page.obj.Resources = pikepdf.Dictionary(Font=pikepdf.Dictionary(F1=pikepdf.Dictionary(
                Type=pikepdf.Name.Font, Subtype=pikepdf.Name.Type1, BaseFont=pikepdf.Name.Helvetica)))
            page.obj.Contents = pdf.make_stream(
                b"BT /F1 16 Tf 20 200 Td (Native text survives) Tj 20 180 Td (Raw 12,000 stays) Tj ET")
            pdf.add_blank_page()
            pdf.add_blank_page()
            pdf.save(self.source)
        self.output = self.root / "output.pdf"
        self.text = self.root / "text.txt"
        self.metadata = self.root / "metadata.json"
        self.arguments = ["pdf_tool", str(self.source), str(self.output), "--text", str(self.text), "--metadata", str(self.metadata)]

    def test_ocr_pages_normalize_but_embedded_pages_stay_verbatim(self):
        lines = [
            {"text": "他說:你好,朋友!快來。", "score": 0.99, "x": 100.0, "y": 50.0, "w": 400.0, "h": 20.0},
            {"text": "圖書館裏有一口鐘與很多書還有很多報紙雜誌", "score": 0.5, "x": 100.0, "y": 80.0, "w": 400.0, "h": 20.0},
        ]
        with patch.object(pdf_tool, "run_rapidocr", return_value={2: (612.0, 792.0, lines)}), \
                patch.dict("os.environ", {"CMS_PDF_FONT": ""}), patch.object(sys, "argv", self.arguments):
            self.assertEqual(0, pdf_tool.main())
        metadata = json.loads(self.metadata.read_text())
        body = self.text.read_text()
        self.assertIn("他说：你好，朋友！快来。", body)
        self.assertIn("图书馆里有一口钟与很多书还有很多报纸杂志", body)
        self.assertIn("Raw 12,000 stays", body)
        self.assertNotIn("12，000", body)
        self.assertEqual([3], metadata["unreadPages"])
        joined = "".join(metadata["warnings"])
        self.assertIn("OCR文字已归一化：半角标点转全角3处、繁体转简体14处", joined)
        self.assertIn("1页识别置信度偏低（第2页）", joined)
        self.assertIn("缺少中文字体文件", joined)


    def test_normalized_text_and_chinese_url_survive_in_both_outputs(self):
        font = Path(os.environ.get("CMS_PDF_FONT", ""))
        if not font.is_file():
            self.skipTest("需要 CMS_PDF_FONT 指向真实中文字体")
        from fpdf import FPDF

        original = "帳篷與鍾先生 https://example.org/圖書?q=歷史"
        normalized = "帐篷与鍾先生 https://example.org/圖書?q=歷史"
        pdf = FPDF(unit="pt", format=(612, 792))
        pdf.add_font("Noto", fname=font)
        pdf.set_font("Noto", size=11)
        pdf.add_page()
        pdf.text(50, 60, original)
        pdf.add_page()
        pdf.output(self.source)
        original_bytes = self.source.read_bytes()
        lines = [{"text": original, "score": 0.99, "x": 50.0, "y": 60.0, "w": 400.0, "h": 20.0}]
        with patch.object(pdf_tool, "run_rapidocr", return_value={2: (612.0, 792.0, lines)}), \
                patch.object(sys, "argv", self.arguments):
            self.assertEqual(0, pdf_tool.main())

        pages = PdfReader(self.output).pages
        self.assertEqual(original, pages[0].extract_text().strip())
        self.assertEqual(normalized, pages[1].extract_text().strip())
        self.assertEqual(f"{original}\n\n{normalized}", self.text.read_text())
        self.assertEqual(original_bytes, self.source.read_bytes())

    def test_overlay_output_is_byte_reproducible(self):
        font = Path(os.environ.get("CMS_PDF_FONT", ""))
        if not font.is_file():
            self.skipTest("需要 CMS_PDF_FONT 指向真实中文字体")
        # pikepdf add_overlay 的随机资源名曾使同一输入两次产出的可搜索 PDF 字节不同，
        # 破坏恢复重读要求的逐字节一致（正文重建校验绑定包哈希）。重跑两次必须逐字节一致，
        # 且隐藏文字层仍可读出。
        lines = [{"text": "野外手册第1页的识别文字。", "score": 0.99, "x": 50.0, "y": 60.0, "w": 300.0, "h": 20.0}]
        outputs = []
        for _ in range(2):
            with patch.object(pdf_tool, "run_rapidocr", return_value={2: (612.0, 792.0, lines)}), \
                    patch.object(sys, "argv", self.arguments):
                self.assertEqual(0, pdf_tool.main())
            outputs.append(self.output.read_bytes())
            self.output.unlink()
        self.assertEqual(outputs[0], outputs[1])
        self.assertIn("野外手册第1页的识别文字。", PdfReader(io.BytesIO(outputs[0])).pages[1].extract_text().replace(" ", ""))


if __name__ == "__main__":
    unittest.main()
