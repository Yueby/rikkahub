#!/usr/bin/env node
/**
 * WCAG 2.2 Level AA 对比度静态校验脚本
 *
 * 校验范围：
 * - web-ui/app/app.css：全部 10 套内置主题的文本配色（SC 1.4.3 / G18: >= 4.5:1，大号文本 G145: >= 3.0:1）
 *   以及 UI 边界与焦点环配色（SC 1.4.11 / G195 / G207: >= 3.0:1）
 * - web-ui/app/components/markdown/markdown.css：全部浅色与深色语法高亮 Token（>= 4.5:1）
 * - @layer base 全局焦点轮廓未降不透明度（不使用 outline-ring/<opacity>）
 */

import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const WEB_UI_ROOT = path.resolve(__dirname, "..");
const APP_CSS_PATH = path.join(WEB_UI_ROOT, "app", "app.css");
const MARKDOWN_CSS_PATH = path.join(WEB_UI_ROOT, "app", "components", "markdown", "markdown.css");

const NORMAL_TEXT_MIN = 4.5;
const LARGE_TEXT_MIN = 3.0;
const UI_COMPONENT_MIN = 3.0;

/** @type {Array<[string, RegExp, "light" | "dark"]>} */
const THEME_SELECTORS = [
  ["default-light", /^:root\s*\{/, "light"],
  ["default-dark", /^\.dark\s*\{/, "dark"],
  ["claude-light", /^:root\[data-theme="claude"\]\s*\{/, "light"],
  ["claude-dark", /^:root\.dark\[data-theme="claude"\]\s*\{/, "dark"],
  ["t3-chat-light", /^:root\[data-theme="t3-chat"\]\s*\{/, "light"],
  ["t3-chat-dark", /^:root\.dark\[data-theme="t3-chat"\]\s*\{/, "dark"],
  ["mono-light", /^:root\[data-theme="mono"\]\s*\{/, "light"],
  ["mono-dark", /^:root\.dark\[data-theme="mono"\]\s*\{/, "dark"],
  ["bubblegum-light", /^:root\[data-theme="bubblegum"\]\s*\{/, "light"],
  ["bubblegum-dark", /^:root\.dark\[data-theme="bubblegum"\]\s*\{/, "dark"],
];

/** @type {Array<{ fg: string, bg: string, largeText?: boolean }>} */
const CORE_TEXT_PAIRS = [
  { fg: "--foreground", bg: "--background" },
  { fg: "--card-foreground", bg: "--card" },
  { fg: "--popover-foreground", bg: "--popover" },
  { fg: "--primary-foreground", bg: "--primary" },
  { fg: "--secondary-foreground", bg: "--secondary" },
  { fg: "--muted-foreground", bg: "--muted" },
  { fg: "--muted-foreground", bg: "--background" },
  { fg: "--muted-foreground", bg: "--card" },
  { fg: "--accent-foreground", bg: "--accent" },
  { fg: "--destructive-foreground", bg: "--destructive" },
  { fg: "--destructive", bg: "--background" },
  { fg: "--sidebar-foreground", bg: "--sidebar" },
  { fg: "--sidebar-primary-foreground", bg: "--sidebar-primary" },
  { fg: "--sidebar-accent-foreground", bg: "--sidebar-accent" },
];

/** @type {Array<{ fg: string, bg: string, largeText?: boolean }>} */
const EXTRA_TEXT_PAIRS = [
  { fg: "--primary", bg: "--background" },
  { fg: "--muted-foreground", bg: "--sidebar" },
  { fg: "--destructive", bg: "--sidebar" },
];

/** @type {Array<{ fg: string, bg: string }>} */
const CORE_UI_PAIRS = [
  { fg: "--border", bg: "--background" },
  { fg: "--input", bg: "--background" },
  { fg: "--ring", bg: "--background" },
];

/** @type {Array<{ fg: string, bg: string }>} */
const SIDEBAR_UI_PAIRS = [
  { fg: "--sidebar-border", bg: "--sidebar" },
  { fg: "--sidebar-ring", bg: "--sidebar" },
];

function clamp01(value) {
  return Math.max(0, Math.min(1, value));
}

function srgbToLinear(channel) {
  return channel <= 0.04045 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
}

function oklchToLinearSrgb(L, C, H) {
  const hRad = (H * Math.PI) / 180;
  const a = C * Math.cos(hRad);
  const b = C * Math.sin(hRad);

  const l_ = L + 0.3963377774 * a + 0.2158037573 * b;
  const m_ = L - 0.1055613458 * a - 0.0638541728 * b;
  const s_ = L - 0.0894841775 * a - 1.2914855480 * b;

  const l = l_ * l_ * l_;
  const m = m_ * m_ * m_;
  const s = s_ * s_ * s_;

  const r = +4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s;
  const g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s;
  const bl = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s;

  return [clamp01(r), clamp01(g), clamp01(bl)];
}

function hexToLinearSrgb(hex) {
  const normalized = hex.replace(/^#/, "");
  if (normalized.length !== 6) {
    throw new Error(`Unsupported hex color: ${hex}`);
  }
  const r = parseInt(normalized.slice(0, 2), 16) / 255;
  const g = parseInt(normalized.slice(2, 4), 16) / 255;
  const b = parseInt(normalized.slice(4, 6), 16) / 255;
  return [srgbToLinear(r), srgbToLinear(g), srgbToLinear(b)];
}

function parseColor(rawValue) {
  const value = rawValue.trim();
  if (value.startsWith("oklch(")) {
    const match = value.match(/^oklch\(\s*([\d.]+)\s+([\d.]+)\s+([\d.]+)\s*\)$/);
    if (!match) {
      throw new Error(`Cannot parse OKLCH color: ${value}`);
    }
    return oklchToLinearSrgb(Number(match[1]), Number(match[2]), Number(match[3]));
  }
  if (value.startsWith("#")) {
    return hexToLinearSrgb(value);
  }
  throw new Error(`Unsupported color format: ${value}`);
}

function relativeLuminance([r, g, b]) {
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrastRatio(colorA, colorB) {
  const lumA = relativeLuminance(colorA);
  const lumB = relativeLuminance(colorB);
  const lighter = Math.max(lumA, lumB);
  const darker = Math.min(lumA, lumB);
  return (lighter + 0.05) / (darker + 0.05);
}

function parseThemes(appCss) {
  const blocks = appCss.split(/\n(?=:root|\.dark)/);
  /** @type {Record<string, { mode: "light" | "dark", vars: Record<string, string> }>} */
  const themes = {};

  for (const block of blocks) {
    const trimmed = block.trim();
    for (const [name, pattern, mode] of THEME_SELECTORS) {
      if (pattern.test(trimmed)) {
        const start = trimmed.indexOf("{");
        const end = trimmed.indexOf("}");
        const body = trimmed.slice(start + 1, end);
        /** @type {Record<string, string>} */
        const vars = {};
        for (const match of body.matchAll(/(--[a-z0-9-]+)\s*:\s*([^;]+);/g)) {
          vars[match[1]] = match[2].trim();
        }
        themes[name] = { mode, vars };
      }
    }
  }

  for (const [name] of THEME_SELECTORS) {
    if (!themes[name]) {
      throw new Error(`Missing built-in theme block in app.css: ${name}`);
    }
  }

  return themes;
}

function parseSyntaxTokens(markdownCss) {
  const lightMatch = markdownCss.match(/(?:^|\n)\.code-block-content\s*\{([^}]+)\}/);
  const darkMatch = markdownCss.match(/(?:^|\n)\.dark\s+\.code-block-content\s*\{([^}]+)\}/);

  if (!lightMatch || !darkMatch) {
    throw new Error("Could not locate light/dark .code-block-content syntax palettes in markdown.css");
  }

  const extract = (body) =>
    Array.from(body.matchAll(/(--code-[a-z0-9-]+)\s*:\s*(#[0-9a-fA-F]{6})\s*;/g), (m) => ({
      name: m[1],
      value: m[2],
    }));

  const light = extract(lightMatch[1]);
  const dark = extract(darkMatch[1]);

  if (light.length === 0 || dark.length === 0) {
    throw new Error("No --code-* syntax tokens parsed from markdown.css");
  }

  return { light, dark };
}

function main() {
  const appCss = fs.readFileSync(APP_CSS_PATH, "utf8");
  const markdownCss = fs.readFileSync(MARKDOWN_CSS_PATH, "utf8");

  const themes = parseThemes(appCss);
  const syntaxTokens = parseSyntaxTokens(markdownCss);

  /** @type {string[]} */
  const failures = [];
  let coreTextChecked = 0;
  let extraTextChecked = 0;
  let coreUiChecked = 0;
  let sidebarUiChecked = 0;
  let syntaxChecked = 0;

  for (const [themeName, { vars }] of Object.entries(themes)) {
    for (const pair of CORE_TEXT_PAIRS) {
      coreTextChecked++;
      const min = pair.largeText ? LARGE_TEXT_MIN : NORMAL_TEXT_MIN;
      const ratio = contrastRatio(parseColor(vars[pair.fg]), parseColor(vars[pair.bg]));
      if (ratio < min) {
        failures.push(
          `[text] ${themeName}: ${pair.fg} on ${pair.bg} = ${ratio.toFixed(2)}:1 (min ${min.toFixed(1)}:1)`,
        );
      }
    }

    for (const pair of EXTRA_TEXT_PAIRS) {
      extraTextChecked++;
      const min = pair.largeText ? LARGE_TEXT_MIN : NORMAL_TEXT_MIN;
      const ratio = contrastRatio(parseColor(vars[pair.fg]), parseColor(vars[pair.bg]));
      if (ratio < min) {
        failures.push(
          `[text-extra] ${themeName}: ${pair.fg} on ${pair.bg} = ${ratio.toFixed(2)}:1 (min ${min.toFixed(1)}:1)`,
        );
      }
    }

    for (const pair of CORE_UI_PAIRS) {
      coreUiChecked++;
      const ratio = contrastRatio(parseColor(vars[pair.fg]), parseColor(vars[pair.bg]));
      if (ratio < UI_COMPONENT_MIN) {
        failures.push(
          `[ui] ${themeName}: ${pair.fg} on ${pair.bg} = ${ratio.toFixed(2)}:1 (min ${UI_COMPONENT_MIN.toFixed(1)}:1)`,
        );
      }
    }

    for (const pair of SIDEBAR_UI_PAIRS) {
      sidebarUiChecked++;
      const ratio = contrastRatio(parseColor(vars[pair.fg]), parseColor(vars[pair.bg]));
      if (ratio < UI_COMPONENT_MIN) {
        failures.push(
          `[ui-sidebar] ${themeName}: ${pair.fg} on ${pair.bg} = ${ratio.toFixed(2)}:1 (min ${UI_COMPONENT_MIN.toFixed(1)}:1)`,
        );
      }
    }
  }

  for (const [themeName, { mode, vars }] of Object.entries(themes)) {
    const bgColor = parseColor(vars["--background"]);
    const tokens = mode === "light" ? syntaxTokens.light : syntaxTokens.dark;
    for (const token of tokens) {
      syntaxChecked++;
      const ratio = contrastRatio(parseColor(token.value), bgColor);
      if (ratio < NORMAL_TEXT_MIN) {
        failures.push(
          `[syntax-${mode}] ${themeName}: ${token.name} (${token.value}) on --background = ${ratio.toFixed(2)}:1 (min ${NORMAL_TEXT_MIN.toFixed(1)}:1)`,
        );
      }
    }
  }

  if (/outline-ring\/\d+/.test(appCss)) {
    failures.push("[focus] web-ui/app/app.css must not reduce outline-ring opacity with outline-ring/<n>");
  }

  console.log(
    `Checked ${coreTextChecked} core theme text pairs, ${extraTextChecked} extra text pairs, ` +
      `${coreUiChecked} core UI boundary/ring pairs, ${sidebarUiChecked} sidebar UI pairs, ` +
      `and ${syntaxChecked} syntax token combinations across ${Object.keys(themes).length} themes.`,
  );

  if (failures.length > 0) {
    console.error(`\nContrast check FAILED with ${failures.length} violation(s):`);
    for (const failure of failures) {
      console.error(`  - ${failure}`);
    }
    process.exit(1);
  }

  console.log("Contrast check PASSED with 0 violations.");
}

main();
