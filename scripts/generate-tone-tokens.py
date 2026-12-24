#!/usr/bin/env python3
"""Deterministic Tone UI v1.3 token generator for pure-native Android & iOS (stdlib only).

Reads shared/tokens/tone-tokens.json and deterministically generates:
  - shared/generated/android/ToneTokens.kt   (Jetpack Compose Color / Dp / TextUnit / Spring)
  - shared/generated/ios/ToneTokens.swift    (Swift 6 Sendable adaptive sRGB/Display P3 tokens)

Supports --check to fail on drift in CI without modifying files.
"""

from __future__ import annotations

import argparse
import difflib
import json
import math
from pathlib import Path
import re
import sys
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_INPUT = REPO_ROOT / "shared" / "tokens" / "tone-tokens.json"
DEFAULT_ANDROID_OUT = REPO_ROOT / "shared" / "generated" / "android" / "ToneTokens.kt"
DEFAULT_IOS_OUT = REPO_ROOT / "shared" / "generated" / "ios" / "ToneTokens.swift"

HEX_RE = re.compile(r"^#?([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
RGBA_FUNC_RE = re.compile(
    r"^rgba?\(\s*([0-9.]+)\s*,\s*([0-9.]+)\s*,\s*([0-9.]+)(?:\s*[,/]\s*([0-9.]+%?))?\s*\)$",
    re.IGNORECASE,
)
P3_FUNC_RE = re.compile(
    r"^color\(\s*display-p3\s+([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)(?:\s*/\s*([0-9.]+%?))?\s*\)$",
    re.IGNORECASE,
)

KOTLIN_KEYWORDS = {
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun",
    "if", "in", "interface", "is", "null", "object", "package", "return",
    "super", "this", "throw", "true", "try", "typealias", "typeof", "val",
    "var", "when", "while",
}
SWIFT_KEYWORDS = {
    "associatedtype", "class", "deinit", "enum", "extension", "fileprivate",
    "func", "import", "init", "inout", "internal", "let", "open", "operator",
    "private", "precedencegroup", "protocol", "public", "rethrows", "static",
    "struct", "subscript", "typealias", "var", "break", "case", "catch",
    "continue", "default", "defer", "do", "else", "fallthrough", "for",
    "guard", "if", "in", "repeat", "return", "throw", "switch", "where",
    "while", "as", "false", "is", "nil", "self", "Self", "super", "throws",
    "true", "try",
}


def to_camel_case(raw: str, numeric_prefix: str = "t") -> str:
    cleaned = re.sub(r"^--tone-", "", raw.strip())
    if re.fullmatch(r"[0-9]+(?:\.[0-9]+)?", cleaned):
        return f"{numeric_prefix}{cleaned.replace('.', '_')}"
    parts = [p for p in re.split(r"[^A-Za-z0-9]+", cleaned) if p]
    if not parts:
        raise ValueError(f"Cannot convert token name to camelCase: {raw!r}")
    out = parts[0][0].lower() + parts[0][1:]
    for part in parts[1:]:
        out += part[0].upper() + part[1:]
    if out[0].isdigit():
        out = f"{numeric_prefix}{out}"
    return out


def safe_kotlin_ident(name: str) -> str:
    return f"`{name}`" if name in KOTLIN_KEYWORDS else name


def safe_swift_ident(name: str) -> str:
    return f"`{name}`" if name in SWIFT_KEYWORDS else name


def clamp01(value: float) -> float:
    return max(0.0, min(1.0, float(value)))


def parse_alpha(raw: str | float | int | None) -> float:
    if raw is None:
        return 1.0
    if isinstance(raw, (int, float)):
        return clamp01(float(raw))
    s = str(raw).strip()
    if s.endswith("%"):
        return clamp01(float(s[:-1]) / 100.0)
    return clamp01(float(s))


def parse_color_string(value: str) -> tuple[float, float, float, float]:
    s = value.strip()
    m_hex = HEX_RE.match(s)
    if m_hex:
        h = m_hex.group(1)
        r = int(h[0:2], 16) / 255.0
        g = int(h[2:4], 16) / 255.0
        b = int(h[4:6], 16) / 255.0
        a = int(h[6:8], 16) / 255.0 if len(h) == 8 else 1.0
        return (r, g, b, a)
    m_rgba = RGBA_FUNC_RE.match(s)
    if m_rgba:
        r = clamp01(float(m_rgba.group(1)) / 255.0)
        g = clamp01(float(m_rgba.group(2)) / 255.0)
        b = clamp01(float(m_rgba.group(3)) / 255.0)
        a = parse_alpha(m_rgba.group(4))
        return (r, g, b, a)
    raise ValueError(f"Unsupported sRGB color format: {value!r}")


def parse_p3_value(raw: Any) -> tuple[float, float, float, float] | None:
    if raw is None:
        return None
    if isinstance(raw, str):
        m = P3_FUNC_RE.match(raw.strip())
        if m:
            return (
                clamp01(float(m.group(1))),
                clamp01(float(m.group(2))),
                clamp01(float(m.group(3))),
                parse_alpha(m.group(4)),
            )
        return None
    if isinstance(raw, (list, tuple)) and len(raw) in (3, 4):
        r, g, b = (clamp01(float(raw[0])), clamp01(float(raw[1])), clamp01(float(raw[2])))
        a = clamp01(float(raw[3])) if len(raw) == 4 else 1.0
        return (r, g, b, a)
    if isinstance(raw, dict) and {"r", "g", "b"}.issubset(raw.keys()):
        return (
            clamp01(float(raw["r"])),
            clamp01(float(raw["g"])),
            clamp01(float(raw["b"])),
            parse_alpha(raw.get("a", raw.get("alpha", 1.0))),
        )
    return None


def parse_color_entry(entry: Any) -> dict[str, Any]:
    """Normalize a single color token into sRGB RGBA floats, ARGB hex, and optional Display P3."""
    p3: tuple[float, float, float, float] | None = None
    argb_override: str | None = None

    if isinstance(entry, str):
        r, g, b, a = parse_color_string(entry)
    elif isinstance(entry, dict):
        if "srgb" in entry and isinstance(entry["srgb"], (list, tuple)) and len(entry["srgb"]) >= 3:
            arr = entry["srgb"]
            r, g, b = (clamp01(float(arr[0])), clamp01(float(arr[1])), clamp01(float(arr[2])))
            a = clamp01(float(arr[3])) if len(arr) >= 4 else parse_alpha(entry.get("alpha", 1.0))
        elif "srgb" in entry and isinstance(entry["srgb"], dict):
            sd = entry["srgb"]
            r, g, b = clamp01(float(sd["r"])), clamp01(float(sd["g"])), clamp01(float(sd["b"]))
            a = parse_alpha(sd.get("a", sd.get("alpha", entry.get("alpha", 1.0))))
        else:
            srgb_str = (
                entry.get("raw")
                or entry.get("hex")
                or (entry.get("srgb") if isinstance(entry.get("srgb"), str) else None)
                or entry.get("value")
                or entry.get("fallback")
            )
            if not isinstance(srgb_str, str):
                raise ValueError(f"Color entry missing srgb/hex string: {entry!r}")
            r, g, b, a = parse_color_string(srgb_str)
            if "alpha" in entry:
                a = parse_alpha(entry["alpha"])

        raw_argb = entry.get("argbHex")
        if isinstance(raw_argb, str) and re.fullmatch(r"#?[0-9a-fA-F]{8}", raw_argb.strip()):
            argb_override = "0x" + raw_argb.strip().lstrip("#").upper()

        p3 = parse_p3_value(entry.get("displayP3", entry.get("p3", entry.get("display_p3"))))
    else:
        raise ValueError(f"Unsupported color entry type: {type(entry).__name__}")

    ri, gi, bi, ai = (
        int(round(r * 255)),
        int(round(g * 255)),
        int(round(b * 255)),
        int(round(a * 255)),
    )
    argb_hex = argb_override or f"0x{ai:02X}{ri:02X}{gi:02X}{bi:02X}"
    css_hex = f"#{ri:02X}{gi:02X}{bi:02X}" if ai == 255 else f"#{ri:02X}{gi:02X}{bi:02X}{ai:02X}"
    return {
        "r": round(r, 6),
        "g": round(g, 6),
        "b": round(b, 6),
        "a": round(a, 6),
        "argb_hex": argb_hex,
        "hex": css_hex,
        "p3": tuple(round(x, 6) for x in p3) if p3 is not None else None,
    }


def extract_colors(data: dict[str, Any]) -> tuple[dict[str, dict[str, Any]], dict[str, dict[str, Any]]]:
    """Extract all Light + Dark semantic colors from grouped, categorized, or flat schemas."""
    colors_raw = data.get("colors")
    if not isinstance(colors_raw, dict) or not colors_raw:
        raise ValueError("tone-tokens.json must contain a non-empty 'colors' object")

    light_map: dict[str, dict[str, Any]] = {}
    dark_map: dict[str, dict[str, Any]] = {}

    def register_pair(raw_key: str, light_val: Any, dark_val: Any) -> None:
        key = to_camel_case(raw_key)
        if key in light_map:
            raise ValueError(f"Duplicate color token identifier after normalization: {key!r}")
        light_map[key] = parse_color_entry(light_val)
        dark_map[key] = parse_color_entry(dark_val)

    # Pattern A: colors.{light, dark}.<token>
    if (
        isinstance(colors_raw.get("light"), dict)
        and isinstance(colors_raw.get("dark"), dict)
        and set(colors_raw.keys()).issubset({"light", "dark", "semantic", "meta", "notes", "description"})
    ):
        light_src = colors_raw["light"]
        dark_src = colors_raw["dark"]
        for raw_key in sorted(light_src.keys()):
            if raw_key not in dark_src:
                raise ValueError(f"Color token {raw_key!r} missing from colors.dark")
            register_pair(raw_key, light_src[raw_key], dark_src[raw_key])
        extra_dark = set(dark_src.keys()) - set(light_src.keys())
        if extra_dark:
            raise ValueError(f"Color token(s) missing from colors.light: {sorted(extra_dark)}")
    else:
        for raw_key in sorted(colors_raw.keys()):
            val = colors_raw[raw_key]
            if not isinstance(val, dict):
                continue
            # Pattern B: flat colors.<token>.{light, dark}
            if "light" in val and "dark" in val:
                register_pair(raw_key, val["light"], val["dark"])
                continue
            # Pattern C: categorized colors.<group>.<token>.{light, dark}
            found_nested = False
            for sub_key in sorted(val.keys()):
                sub_val = val[sub_key]
                if isinstance(sub_val, dict) and "light" in sub_val and "dark" in sub_val:
                    register_pair(sub_key, sub_val["light"], sub_val["dark"])
                    found_nested = True
            if not found_nested:
                raise ValueError(
                    f"Color entry {raw_key!r} must define light/dark pairs or contain nested color tokens"
                )

    # Also include media-only glass tokens (mediaGlass.bg / mediaGlass.border) if present.
    media_glass = data.get("mediaGlass")
    if isinstance(media_glass, dict):
        for part in ("bg", "border"):
            mg_entry = media_glass.get(part)
            if isinstance(mg_entry, dict) and "light" in mg_entry and "dark" in mg_entry:
                register_pair(f"glassMedia{part.capitalize()}", mg_entry["light"], mg_entry["dark"])

    if not light_map:
        raise ValueError("No color tokens extracted from tone-tokens.json")
    return light_map, dark_map


def parse_numeric(value: Any) -> float:
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        return float(value)
    if isinstance(value, dict):
        for k in ("value", "px", "dp", "pt", "sp", "ms"):
            if k in value and isinstance(value[k], (int, float)):
                return float(value[k])
    if isinstance(value, str):
        m = re.match(r"^\s*(-?[0-9]+(?:\.[0-9]+)?)\s*(?:px|dp|pt|sp|em|rem|ms)?\s*$", value)
        if m:
            return float(m.group(1))
    raise ValueError(f"Expected numeric token value, got: {value!r}")


def extract_spacing(data: dict[str, Any]) -> dict[str, float]:
    section = data.get("spacing")
    if not isinstance(section, dict) or not section:
        raise ValueError("tone-tokens.json missing non-empty 'spacing' section")

    out: dict[str, float] = {}
    if isinstance(section.get("scalePtDp"), dict):
        for k in sorted(section["scalePtDp"].keys(), key=lambda x: (float(x) if re.fullmatch(r"[0-9.]+", x) else 9999.0, x)):
            out[to_camel_case(k, numeric_prefix="space")] = parse_numeric(section["scalePtDp"][k])
    if isinstance(section.get("semanticPtDp"), dict):
        for k in sorted(section["semanticPtDp"].keys()):
            out[to_camel_case(k, numeric_prefix="space")] = parse_numeric(section["semanticPtDp"][k])

    if not out:
        for k in sorted(section.keys()):
            try:
                out[to_camel_case(k, numeric_prefix="space")] = parse_numeric(section[k])
            except ValueError:
                continue

    if not out:
        raise ValueError("No numeric tokens extracted from 'spacing'")
    return out


def extract_radii(data: dict[str, Any]) -> tuple[dict[str, float], float]:
    section = data.get("radii", data.get("radius"))
    if not isinstance(section, dict) or not section:
        raise ValueError("tone-tokens.json missing non-empty 'radii' section")

    smoothing = float(section.get("cornerSmoothing", 0.65)) if isinstance(section.get("cornerSmoothing"), (int, float)) else 0.65
    src = section["scalePtDp"] if isinstance(section.get("scalePtDp"), dict) else section
    out: dict[str, float] = {}
    for k in sorted(src.keys()):
        if k in {"description", "notes", "unit", "cornerShape", "pillCornerShape", "cornerSmoothing", "concentricRule", "nativeMapping"}:
            continue
        try:
            out[to_camel_case(k, numeric_prefix="r")] = parse_numeric(src[k])
        except ValueError:
            continue
    if not out:
        raise ValueError("No numeric tokens extracted from 'radii'")
    return out, smoothing


def extract_typography(data: dict[str, Any]) -> dict[str, dict[str, Any]]:
    raw_typo = data.get("typography")
    if not isinstance(raw_typo, dict) or not raw_typo:
        raise ValueError("tone-tokens.json must contain a non-empty 'typography' object")

    scale_src = raw_typo.get("scale") if isinstance(raw_typo.get("scale"), dict) else raw_typo
    out: dict[str, dict[str, Any]] = {}
    for raw_key in sorted(scale_src.keys()):
        entry = scale_src[raw_key]
        if not isinstance(entry, dict):
            continue
        size_raw = entry.get("sizeSpPt", entry.get("size", entry.get("fontSize", entry.get("font_size"))))
        if size_raw is None:
            continue
        size = parse_numeric(size_raw)
        lh_raw = entry.get(
            "lineHeightSpPt",
            entry.get("lineHeight", entry.get("line_height", entry.get("lineHeightMultiplier"))),
        )
        if lh_raw is not None:
            lh_num = parse_numeric(lh_raw)
            line_height = round(size * lh_num, 2) if lh_num <= 3.0 else lh_num
        else:
            line_height = round(size * 1.4, 2)
        weight_raw = entry.get("weight", entry.get("fontWeight", entry.get("font_weight", 400)))
        weight = int(round(parse_numeric(weight_raw)))
        tracking_raw = entry.get(
            "trackingEm",
            entry.get("letterSpacingEm", entry.get("letter_spacing_em", entry.get("tracking", 0.0))),
        )
        tracking = parse_numeric(tracking_raw) if tracking_raw is not None else 0.0
        out[to_camel_case(raw_key, numeric_prefix="size")] = {
            "size": size,
            "line_height": line_height,
            "weight": weight,
            "tracking_em": tracking,
        }
    if not out:
        raise ValueError("No typography scale entries found in tone-tokens.json")
    return out


def extract_springs(data: dict[str, Any]) -> dict[str, dict[str, float | int]]:
    raw_motion = data.get("motion", data.get("springs"))
    if not isinstance(raw_motion, dict) or not raw_motion:
        raise ValueError("tone-tokens.json must contain a non-empty 'motion' or 'springs' object")

    springs_src = raw_motion.get("springs") if isinstance(raw_motion.get("springs"), dict) else raw_motion
    out: dict[str, dict[str, float | int]] = {}
    for raw_key in sorted(springs_src.keys()):
        entry = springs_src[raw_key]
        if not isinstance(entry, dict):
            continue
        stiffness = parse_numeric(entry.get("stiffness", 380.0))
        damping = parse_numeric(entry.get("damping", 30.0))
        mass = parse_numeric(entry.get("mass", 1.0))

        compose_cfg = entry.get("compose") if isinstance(entry.get("compose"), dict) else {}
        swiftui_cfg = entry.get("swiftui") if isinstance(entry.get("swiftui"), dict) else {}

        damping_ratio_raw = compose_cfg.get(
            "dampingRatio", entry.get("dampingRatio", entry.get("damping_ratio"))
        )
        if damping_ratio_raw is not None:
            damping_ratio = parse_numeric(damping_ratio_raw)
        else:
            damping_ratio = damping / (2.0 * math.sqrt(stiffness * mass))

        compose_stiffness = parse_numeric(compose_cfg.get("stiffness", stiffness / mass))
        duration_ms_raw = entry.get(
            "roundedSettleMs",
            entry.get("settleMs", entry.get("durationMs", entry.get("duration_ms", 220))),
        )
        duration_ms = int(round(parse_numeric(duration_ms_raw)))

        response_raw = swiftui_cfg.get("response", entry.get("response"))
        if response_raw is not None:
            response_sec = parse_numeric(response_raw)
        else:
            response_sec = round(duration_ms / 1000.0, 4)

        bounce_raw = entry.get("bounce")
        if bounce_raw is not None:
            bounce = parse_numeric(bounce_raw)
        else:
            bounce = max(0.0, min(0.5, round(1.0 - damping_ratio, 4)))

        damping_fraction = parse_numeric(swiftui_cfg.get("dampingFraction", damping_ratio))

        out[to_camel_case(raw_key)] = {
            "stiffness": round(stiffness, 3),
            "compose_stiffness": round(compose_stiffness, 3),
            "damping": round(damping, 3),
            "mass": round(mass, 3),
            "damping_ratio": round(damping_ratio, 4),
            "damping_fraction": round(damping_fraction, 4),
            "response": round(response_sec, 4),
            "duration_ms": duration_ms,
            "bounce": round(bounce, 4),
        }
    if not out:
        raise ValueError("No spring presets found in tone-tokens.json")
    return out


def extract_touch_targets(data: dict[str, Any]) -> dict[str, float]:
    extracted: dict[str, float] = {}
    for key in ("touchTargets", "touch_targets", "a11y"):
        section = data.get(key)
        if not isinstance(section, dict):
            continue
        for k in sorted(section.keys()):
            val = section[k]
            if k == "iconSizesPtDp" and isinstance(val, dict):
                for ik in sorted(val.keys()):
                    extracted[to_camel_case(f"icon_{ik}")] = parse_numeric(val[ik])
                continue
            try:
                extracted[to_camel_case(k)] = parse_numeric(val)
            except ValueError:
                continue
        if extracted:
            return extracted
    return {"androidMinDp": 48.0, "iosMinPt": 44.0}


def extract_meta(data: dict[str, Any]) -> tuple[str, str]:
    meta = data.get("meta") if isinstance(data.get("meta"), dict) else {}
    version = str(
        meta.get("toneVersion")
        or data.get("version")
        or data.get("specVersion")
        or "1.3.0"
    )
    brand = str(
        meta.get("systemId")
        or data.get("brand")
        or data.get("brandCode")
        or "TN-BRAND-111"
    )
    return version, brand


def fmt_num(value: float) -> str:
    if abs(value - round(value)) < 1e-6:
        return str(int(round(value)))
    return f"{value:.4f}".rstrip("0").rstrip(".")


def fmt_float(value: float) -> str:
    s = f"{value:.6f}".rstrip("0").rstrip(".")
    return f"{s}.0" if "." not in s else s


def generate_kotlin(data: dict[str, Any]) -> str:
    spec_version, brand_code = extract_meta(data)
    light_colors, dark_colors = extract_colors(data)
    spacing = extract_spacing(data)
    radii, corner_smoothing = extract_radii(data)
    typography = extract_typography(data)
    springs = extract_springs(data)
    touch_targets = extract_touch_targets(data)

    color_keys = sorted(light_colors.keys())

    lines: list[str] = [
        "// GENERATED FILE — DO NOT HAND-EDIT.",
        f"// Source: shared/tokens/tone-tokens.json (Tone UI v{spec_version} / {brand_code})",
        "// Regenerate with: python3 scripts/generate-tone-tokens.py",
        "",
        "package com.fdbase.mobile.core.tone.tokens",
        "",
        "import androidx.compose.animation.core.SpringSpec",
        "import androidx.compose.animation.core.spring",
        "import androidx.compose.runtime.Immutable",
        "import androidx.compose.ui.graphics.Color",
        "import androidx.compose.ui.unit.Dp",
        "import androidx.compose.ui.unit.TextUnit",
        "import androidx.compose.ui.unit.dp",
        "import androidx.compose.ui.unit.sp",
        "",
        "@Immutable",
        "data class ToneColorPalette(",
    ]
    for idx, key in enumerate(color_keys):
        comma = "," if idx < len(color_keys) - 1 else ""
        lines.append(f"    val {safe_kotlin_ident(key)}: Color{comma}")
    lines.extend([
        ")",
        "",
        "@Immutable",
        "data class ToneTypeScaleSpec(",
        "    val fontSize: TextUnit,",
        "    val lineHeight: TextUnit,",
        "    val fontWeight: Int,",
        "    val letterSpacingEm: Float,",
        ")",
        "",
        "@Immutable",
        "data class ToneSpringPreset(",
        "    val dampingRatio: Float,",
        "    val stiffness: Float,",
        "    val settleMs: Int,",
        ") {",
        "    fun <T> toComposeSpring(): SpringSpec<T> = spring(",
        "        dampingRatio = dampingRatio,",
        "        stiffness = stiffness,",
        "    )",
        "}",
        "",
        "object ToneTokens {",
        f'    const val SPEC_VERSION: String = "{spec_version}"',
        f'    const val BRAND_CODE: String = "{brand_code}"',
        "    const val SUPERELLIPSE_EXPONENT: Float = 1.75f",
        f"    const val CORNER_SMOOTHING: Float = {fmt_float(corner_smoothing)}f",
        "",
        "    val LightColors: ToneColorPalette = ToneColorPalette(",
    ])
    for idx, key in enumerate(color_keys):
        c = light_colors[key]
        comma = "," if idx < len(color_keys) - 1 else ""
        lines.append(f"        {safe_kotlin_ident(key)} = Color({c['argb_hex']}L){comma}")
    lines.extend([
        "    )",
        "",
        "    val DarkColors: ToneColorPalette = ToneColorPalette(",
    ])
    for idx, key in enumerate(color_keys):
        c = dark_colors[key]
        comma = "," if idx < len(color_keys) - 1 else ""
        lines.append(f"        {safe_kotlin_ident(key)} = Color({c['argb_hex']}L){comma}")
    lines.extend([
        "    )",
        "",
        "    object Spacing {",
    ])
    for key, val in spacing.items():
        lines.append(f"        val {safe_kotlin_ident(key)}: Dp = {fmt_num(val)}.dp")
    lines.extend([
        "    }",
        "",
        "    object Radii {",
    ])
    for key, val in radii.items():
        lines.append(f"        val {safe_kotlin_ident(key)}: Dp = {fmt_num(val)}.dp")
    lines.extend([
        "    }",
        "",
        "    object TouchTargets {",
    ])
    for key, val in touch_targets.items():
        lines.append(f"        val {safe_kotlin_ident(key)}: Dp = {fmt_num(val)}.dp")
    lines.extend([
        "    }",
        "",
        "    object Typography {",
    ])
    for key, spec in typography.items():
        lines.append(
            f"        val {safe_kotlin_ident(key)}: ToneTypeScaleSpec = ToneTypeScaleSpec("
            f"fontSize = {fmt_num(spec['size'])}.sp, "
            f"lineHeight = {fmt_num(spec['line_height'])}.sp, "
            f"fontWeight = {spec['weight']}, "
            f"letterSpacingEm = {fmt_float(spec['tracking_em'])}f)"
        )
    lines.extend([
        "    }",
        "",
        "    object Motion {",
    ])
    for key, sp in springs.items():
        lines.append(
            f"        val {safe_kotlin_ident(key)}: ToneSpringPreset = ToneSpringPreset("
            f"dampingRatio = {fmt_float(float(sp['damping_ratio']))}f, "
            f"stiffness = {fmt_float(float(sp['compose_stiffness']))}f, "
            f"settleMs = {int(sp['duration_ms'])})"
        )
    lines.extend([
        "    }",
        "}",
        "",
    ])
    return "\n".join(lines)


def _swift_color_value_expr(c: dict[str, Any]) -> str:
    p3 = c["p3"]
    if p3 is not None:
        p3_args = (
            f"p3Red: {fmt_float(p3[0])}, p3Green: {fmt_float(p3[1])}, "
            f"p3Blue: {fmt_float(p3[2])}"
        )
    else:
        p3_args = "p3Red: nil, p3Green: nil, p3Blue: nil"
    return (
        f'ToneColorValue(hex: "{c["hex"]}", '
        f"srgbRed: {fmt_float(c['r'])}, srgbGreen: {fmt_float(c['g'])}, "
        f"srgbBlue: {fmt_float(c['b'])}, alpha: {fmt_float(c['a'])}, {p3_args})"
    )


def generate_swift(data: dict[str, Any]) -> str:
    spec_version, brand_code = extract_meta(data)
    light_colors, dark_colors = extract_colors(data)
    spacing = extract_spacing(data)
    radii, corner_smoothing = extract_radii(data)
    typography = extract_typography(data)
    springs = extract_springs(data)
    touch_targets = extract_touch_targets(data)

    color_keys = sorted(light_colors.keys())

    lines: list[str] = [
        "// GENERATED FILE — DO NOT HAND-EDIT.",
        f"// Source: shared/tokens/tone-tokens.json (Tone UI v{spec_version} / {brand_code})",
        "// Regenerate with: python3 scripts/generate-tone-tokens.py",
        "",
        "import CoreGraphics",
        "import SwiftUI",
        "#if canImport(UIKit)",
        "import UIKit",
        "#endif",
        "",
        "public struct ToneColorValue: Sendable, Hashable {",
        "    public let hex: String",
        "    public let srgbRed: Double",
        "    public let srgbGreen: Double",
        "    public let srgbBlue: Double",
        "    public let alpha: Double",
        "    public let p3Red: Double?",
        "    public let p3Green: Double?",
        "    public let p3Blue: Double?",
        "",
        "    public init(",
        "        hex: String,",
        "        srgbRed: Double,",
        "        srgbGreen: Double,",
        "        srgbBlue: Double,",
        "        alpha: Double = 1.0,",
        "        p3Red: Double? = nil,",
        "        p3Green: Double? = nil,",
        "        p3Blue: Double? = nil",
        "    ) {",
        "        self.hex = hex",
        "        self.srgbRed = srgbRed",
        "        self.srgbGreen = srgbGreen",
        "        self.srgbBlue = srgbBlue",
        "        self.alpha = alpha",
        "        self.p3Red = p3Red",
        "        self.p3Green = p3Green",
        "        self.p3Blue = p3Blue",
        "    }",
        "",
        "    public var color: Color {",
        "        if let r = p3Red, let g = p3Green, let b = p3Blue {",
        "            return Color(.displayP3, red: r, green: g, blue: b, opacity: alpha)",
        "        }",
        "        return srgbColor",
        "    }",
        "",
        "    public var srgbColor: Color {",
        "        Color(.sRGB, red: srgbRed, green: srgbGreen, blue: srgbBlue, opacity: alpha)",
        "    }",
        "}",
        "",
        "public struct ToneAdaptiveColor: Sendable, Hashable {",
        "    public let light: ToneColorValue",
        "    public let dark: ToneColorValue",
        "",
        "    public init(light: ToneColorValue, dark: ToneColorValue) {",
        "        self.light = light",
        "        self.dark = dark",
        "    }",
        "",
        "    public func color(for colorScheme: ColorScheme) -> Color {",
        "        colorScheme == .dark ? dark.color : light.color",
        "    }",
        "",
        "    #if canImport(UIKit)",
        "    public var adaptiveColor: Color {",
        "        let lightValue = light",
        "        let darkValue = dark",
        "        return Color(UIColor { traits in",
        "            let active = traits.userInterfaceStyle == .dark ? darkValue : lightValue",
        "            if let r = active.p3Red, let g = active.p3Green, let b = active.p3Blue {",
        "                return UIColor(displayP3Red: r, green: g, blue: b, alpha: active.alpha)",
        "            }",
        "            return UIColor(",
        "                red: active.srgbRed,",
        "                green: active.srgbGreen,",
        "                blue: active.srgbBlue,",
        "                alpha: active.alpha",
        "            )",
        "        })",
        "    }",
        "    #endif",
        "}",
        "",
        "public struct ToneTypeScaleSpec: Sendable, Hashable {",
        "    public let size: CGFloat",
        "    public let lineHeight: CGFloat",
        "    public let weight: Int",
        "    public let letterSpacingEm: CGFloat",
        "",
        "    public init(size: CGFloat, lineHeight: CGFloat, weight: Int, letterSpacingEm: CGFloat) {",
        "        self.size = size",
        "        self.lineHeight = lineHeight",
        "        self.weight = weight",
        "        self.letterSpacingEm = letterSpacingEm",
        "    }",
        "}",
        "",
        "public struct ToneSpringPreset: Sendable, Hashable {",
        "    public let response: Double",
        "    public let dampingFraction: Double",
        "    public let bounce: Double",
        "    public let stiffness: Double",
        "    public let damping: Double",
        "    public let settleMs: Int",
        "",
        "    public init(",
        "        response: Double,",
        "        dampingFraction: Double,",
        "        bounce: Double,",
        "        stiffness: Double,",
        "        damping: Double,",
        "        settleMs: Int",
        "    ) {",
        "        self.response = response",
        "        self.dampingFraction = dampingFraction",
        "        self.bounce = bounce",
        "        self.stiffness = stiffness",
        "        self.damping = damping",
        "        self.settleMs = settleMs",
        "    }",
        "",
        "    public var animation: Animation {",
        "        .spring(duration: response, bounce: bounce)",
        "    }",
        "}",
        "",
        "public enum ToneTokens: Sendable {",
        f'    public static let specVersion: String = "{spec_version}"',
        f'    public static let brandCode: String = "{brand_code}"',
        "    public static let superellipseExponent: CGFloat = 1.75",
        f"    public static let cornerSmoothing: CGFloat = {fmt_float(corner_smoothing)}",
        "",
        "    public enum Colors: Sendable {",
    ]
    for key in color_keys:
        ident = safe_swift_ident(key)
        lines.append(
            f"        public static let {ident} = ToneAdaptiveColor(\n"
            f"            light: {_swift_color_value_expr(light_colors[key])},\n"
            f"            dark: {_swift_color_value_expr(dark_colors[key])}\n"
            "        )"
        )
    lines.extend([
        "    }",
        "",
        "    public enum Spacing: Sendable {",
    ])
    for key, val in spacing.items():
        lines.append(f"        public static let {safe_swift_ident(key)}: CGFloat = {fmt_float(val)}")
    lines.extend([
        "    }",
        "",
        "    public enum Radii: Sendable {",
    ])
    for key, val in radii.items():
        lines.append(f"        public static let {safe_swift_ident(key)}: CGFloat = {fmt_float(val)}")
    lines.extend([
        "    }",
        "",
        "    public enum TouchTargets: Sendable {",
    ])
    for key, val in touch_targets.items():
        lines.append(f"        public static let {safe_swift_ident(key)}: CGFloat = {fmt_float(val)}")
    lines.extend([
        "    }",
        "",
        "    public enum Typography: Sendable {",
    ])
    for key, spec in typography.items():
        lines.append(
            f"        public static let {safe_swift_ident(key)} = ToneTypeScaleSpec("
            f"size: {fmt_float(spec['size'])}, "
            f"lineHeight: {fmt_float(spec['line_height'])}, "
            f"weight: {spec['weight']}, "
            f"letterSpacingEm: {fmt_float(spec['tracking_em'])})"
        )
    lines.extend([
        "    }",
        "",
        "    public enum Motion: Sendable {",
    ])
    for key, sp in springs.items():
        lines.append(
            f"        public static let {safe_swift_ident(key)} = ToneSpringPreset("
            f"response: {fmt_float(float(sp['response']))}, "
            f"dampingFraction: {fmt_float(float(sp['damping_fraction']))}, "
            f"bounce: {fmt_float(float(sp['bounce']))}, "
            f"stiffness: {fmt_float(float(sp['stiffness']))}, "
            f"damping: {fmt_float(float(sp['damping']))}, "
            f"settleMs: {int(sp['duration_ms'])})"
        )
    lines.extend([
        "    }",
        "}",
        "",
    ])
    return "\n".join(lines)


def write_or_check(path: Path, expected: str, check_only: bool) -> bool:
    if check_only:
        if not path.is_file():
            print(f"ERROR: Missing generated token file: {path}", file=sys.stderr)
            return False
        actual = path.read_text(encoding="utf-8")
        if actual != expected:
            diff = "".join(
                difflib.unified_diff(
                    actual.splitlines(keepends=True),
                    expected.splitlines(keepends=True),
                    fromfile=str(path),
                    tofile=f"{path} (expected)",
                    n=2,
                )
            )
            print(f"ERROR: Token drift detected in {path}:\n{diff[:2000]}", file=sys.stderr)
            return False
        return True

    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(expected, encoding="utf-8")
    return True


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Generate deterministic Kotlin Compose & SwiftUI Tone UI v1.3 token files"
    )
    parser.add_argument("--input", type=Path, default=DEFAULT_INPUT)
    parser.add_argument("--android-out", type=Path, default=DEFAULT_ANDROID_OUT)
    parser.add_argument("--ios-out", type=Path, default=DEFAULT_IOS_OUT)
    parser.add_argument(
        "--check",
        action="store_true",
        help="Verify generated files match tone-tokens.json without modifying disk",
    )
    args = parser.parse_args(argv)

    if not args.input.is_file():
        print(f"ERROR: Token SSOT not found: {args.input}", file=sys.stderr)
        return 1

    data = json.loads(args.input.read_text(encoding="utf-8"))
    kotlin_src = generate_kotlin(data)
    swift_src = generate_swift(data)

    ok_kt = write_or_check(args.android_out, kotlin_src, args.check)
    ok_sw = write_or_check(args.ios_out, swift_src, args.check)
    if not (ok_kt and ok_sw):
        if args.check:
            print(
                "Run 'python3 scripts/generate-tone-tokens.py' to regenerate ToneTokens.kt and ToneTokens.swift.",
                file=sys.stderr,
            )
        return 1

    action = "verified (in sync)" if args.check else "generated"
    print(f"PASS: Tone UI tokens {action} -> {args.android_out.name} & {args.ios_out.name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
