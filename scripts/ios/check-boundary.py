"""Local, dependency-free checks for the iPhone source and the unsigned IPA."""
from __future__ import annotations

import json
import plistlib
import re
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path, PurePosixPath

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "ios/PARSE"
PROJECT = ROOT / "ios/PARSE.xcodeproj"
ANDROID = ROOT / "core/src/main/java/com/pricetrace"


def require(condition: bool, detail: str) -> None:
    if not condition:
        raise SystemExit("PARSE iOS check failed: " + detail)


def text(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def check_sources() -> None:
    source = text(PROJECT / "project.pbxproj")
    defined = re.findall(r"(?m)^\s*([A-F0-9]{24})[^=]*=\s*\{", source)
    referenced = set(re.findall(r"\b[A-F0-9]{24}\b", source))
    require(len(defined) == len(set(defined)) and set(defined) == referenced, "Xcode object references")
    scheme = ET.parse(PROJECT / "xcshareddata/xcschemes/PARSE.xcscheme")
    targets = {entry.attrib["BlueprintIdentifier"] for entry in scheme.iter("BuildableReference")}
    require(len(targets) == 1 and targets <= referenced, "shared scheme")
    swift = {str(file.relative_to(APP).as_posix()) for file in APP.rglob("*.swift")}
    referenced_swift = set(re.findall(r'path = "([^"]+\.swift)"', source))
    require(swift == referenced_swift and len(swift) >= 10, "source membership")
    require("ContractTests" not in source and "Tests/" not in source, "fixture in product")
    require("com.pricetrace.receiptocr" in source, "bundle identifier")
    plist = plistlib.loads((APP / "Info.plist").read_bytes())
    require(plist.get("NSCameraUsageDescription") and "NSAppTransportSecurity" not in plist, "camera or TLS policy")
    icons = APP / "Assets.xcassets/AppIcon.appiconset"
    name = json.loads(text(icons / "Contents.json"))["images"][0]["filename"]
    require((icons / name).read_bytes() == (ROOT / "design/app-icon/launcher-icon-1024.png").read_bytes(), "app icon")

    cloud = text(APP / "Core/Cloud.swift")
    review = text(APP / "Core/Review.swift")
    paths = re.findall(r'^\s*[A-Z_]+\("([^"]+)"', text(ANDROID / "receiptocr/soma/SomaTransport.kt"), re.M)
    require(len(paths) == 12 and all(f'"{route}"' in cloud for route in paths), "Android API parity")
    required = text(ANDROID / "receiptscanner/nutrition/NutritionLabelModels.kt")
    keys = re.findall(r'^\s*\w+\("([a-z_]+)", "[^"]+",\s*"(?:g|mg|kcal)"', required, re.M)
    require(len(keys) == 11 and keys == re.findall(r'Nutrient\("(\w+)"', review), "nutrition schema")
    expected = {"schema", "type", "verified", "merchant", "issuedOn", "issuedAt", "currency", "totalMinor",
                "lineCount", "productName", "brand", "basisAmount", "basisUnit", "nutrients", "purchaseCount",
                "productCount", "nutritionCount", "consumptionCount", "priceCount"}
    body = review.split("struct Summary:")[1].split("var title:")[0]
    require(set(re.findall(r"^\s*(?:let|var) (\w+):", body, re.M)) == expected, "summary allowlist")
    require("let body: Summary" in cloud and 'let consent = "parse-private-v1"' in cloud
            and "let base = 0" in cloud and 'let kind = "review"' in cloud, "create-only consent")
    app_code = "\n".join(text(APP / file) for file in sorted(swift))
    require(len(re.findall(r"\.save\(preview, session:", app_code)) == 1, "single explicit upload path")
    require(not re.search(r"\b(?:print|debugPrint|NSLog|os_log|dump)\s*\(", app_code), "product logging")
    require(re.findall(r'https?://[^"\s]+', app_code) ==
            ["https://cpdcoomwikycgksnwwdo.supabase.co/functions/v1/soma-parse/v1/"], "unexpected host")
    print(f"PASS PARSE source boundary ({len(swift)} Swift sources, {len(paths)} routes, {len(keys)} nutrients)")


def check_package(path: Path) -> None:
    prefix = "Payload/PARSE.app/"
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)) and archive.testzip() is None, "invalid zip")
        for name in names:
            require((name == "Payload/" or name.startswith(prefix)) and ".." not in PurePosixPath(name).parts,
                    "unexpected archive location")
            require(not re.search(r"(?i)(?:_CodeSignature|embedded\.mobileprovision|\.env|\.p12|\.pem|\.swift|draft\.json|source-\d+|ContractTests)", name),
                    "private or signing material")
        require(prefix + "PARSE" in names and prefix + "Assets.car" in names, "application or icon missing")
        plist = plistlib.loads(archive.read(prefix + "Info.plist"))
        require(plist["CFBundleIdentifier"] == "com.pricetrace.receiptocr"
                and plist["CFBundleExecutable"] == "PARSE" and plist["CFBundleSupportedPlatforms"] == ["iPhoneOS"]
                and plist["UIDeviceFamily"] == [1], "wrong iOS product")
        executable = archive.read(prefix + "PARSE")
        require(not re.search(rb"(?:sb_(?:secret|publishable)_[a-zA-Z0-9_-]{12,}|AIza[0-9A-Za-z_-]{35}|-----BEGIN [A-Z ]*PRIVATE KEY-----|RAW_SECRET_INPUT|OCR_NEVER_SEND)", executable),
                "credential or fixture marker")
        require(archive.getinfo(prefix + "PARSE").external_attr >> 16 & 0o111, "missing executable permission")
    print("PASS unsigned PARSE iPhone package")


if __name__ == "__main__":
    check_sources()
    if len(sys.argv) == 2:
        check_package(Path(sys.argv[1]))
