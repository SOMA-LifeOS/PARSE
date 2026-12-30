"""Local, offline checks also run in the Android unit test job."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]


class AndroidChecks(unittest.TestCase):
    def test_android_uses_only_public_project_configuration(self):
        build = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn("PARSE_SOMA_PROJECT_REF", build)
        for member in ["DEFAULT_NUTRITION_EMAIL", "DEFAULT_NUTRITION_PASSWORD", "DEFAULT_GEMINI_API_KEY", "readDotEnv", "personalBuildFields"]:
            self.assertNotIn(member, build)
        self.assertNotIn('file(".env")', build)
        desktop = (ROOT / "desktop-app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertNotIn('file(".env")', desktop)

    def test_account_entries_do_not_offer_legacy_connection_forms(self):
        for module in ("app", "desktop-app"):
            names = ("ReceiptScreens.kt", "InformationDeliveryPanel.kt") if module == "app" else ("InformationDeliveryPanel.kt",)
            for name in names:
                path, = (ROOT / module / "src/main").rglob(name)
                source = path.read_text(encoding="utf-8")
                for field in ["_supabase_url", "_publishable_key", "수신 서버 주소", "공개 연결 키", "수신 계정 이메일"]:
                    self.assertNotIn(field, source)
        screen, = (ROOT / "app/src/main").rglob("ReceiptScreens.kt")
        text = screen.read_text(encoding="utf-8").split("private fun ApiSettingsScreen(", 1)[1]
        self.assertLess(text.index("AccountEntry("), text.index("GeminiApiSettingsCard("))

    def test_shared_light_dark_and_status_colors(self):
        # Compare both palettes and the status getters without depending on Compose.
        def tokens(module):
            path, = (ROOT / module / "src/main").rglob("OcrSemanticTokens.kt")
            return [line.strip() for line in path.read_text(encoding="utf-8").splitlines()
                    if line.strip() and not line.startswith(("package ", "import "))]

        mobile, desktop = tokens("app"), tokens("desktop-app")
        payment, = [line for line in desktop if line.startswith("val payment:")]
        desktop.remove(payment)
        self.assertEqual(mobile, desktop)
        for scheme in ("light", "dark"):
            self.assertIn(f"val {scheme} = {scheme}ColorScheme(", mobile)
        for state in ("success", "warning", "disabledContent", "disabledSurface"):
            getter, = [line for line in mobile if line.startswith(f"val {state}:")]
            self.assertIn("isSystemInDarkTheme()", getter)
            self.assertEqual(len(re.findall(r"Color\(0x[0-9A-Fa-f]{8}\)", getter)), 2)


if __name__ == "__main__":
    unittest.main()
