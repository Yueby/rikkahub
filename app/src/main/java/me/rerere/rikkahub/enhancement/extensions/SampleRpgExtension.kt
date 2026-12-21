package me.rerere.rikkahub.enhancement.extensions

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

object SampleRpgExtension {
    val manifest = ExtensionManifest(
        id = "sample-rpg-kit",
        name = "示例：RPG 状态栏与掷骰工具",
        version = "1.1.1",
        description = "将 [rpg-status] 文本显示为状态卡片，支持掷骰和持久笔记。",
        capabilities = ExtensionCapability.entries.toSet(),
        permissions = ExtensionPermissions(kv = true),
        commands = listOf(
            ExtensionCommandSpec("roll", "本地掷骰（不消耗 Token）", "2d6+3"),
            ExtensionCommandSpec("note", "管理持久化 RPG 笔记", "list | read <key> | write <key> <value> | delete <key>"),
        ),
        tools = listOf(
            ExtensionToolSpec(
                name = "roll_dice",
                description = "Roll dice using NdM[+/-K], for example 2d6+3.",
                parameters = Json.decodeFromString<JsonObject>("""{"expr":{"type":"string"}}"""),
                required = listOf("expr"),
            ),
            ExtensionToolSpec(
                name = "rpg_note",
                description = "Read, write, list, or delete a saved RPG note.",
                parameters = Json.decodeFromString<JsonObject>(
                    """{"action":{"type":"string","enum":["read","write","list","delete"]},"key":{"type":"string"},"value":{"type":"string"}}"""
                ),
                required = listOf("action"),
            ),
        ),
    )

    val scriptSource = """
        const escapeHtml = value => String(value ?? '').replace(/[&<>"']/g, ch => ({
            '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
        })[ch]);

        function meter(label, raw, color) {
            const [current, max] = String(raw ?? '').split('/').map(Number);
            const percent = max > 0 && Number.isFinite(current)
                ? Math.round(Math.max(0, Math.min(1, current / max)) * 100) : 0;
            return '<div class="stat"><span>' + label + '</span><span>' + escapeHtml(raw || '—') +
                '</span><progress aria-label="' + label + '" max="100" value="' + percent +
                '" style="accent-color:' + color + '"></progress></div>';
        }

        const statusBlocks = () => /\[rpg-status\]([\s\S]*?)\[\/rpg-status\]/gi;
        const notePrefix = 'note:';
        const noteKeys = () => RikkaExt.kv.keys().filter(key => key.startsWith(notePrefix)).sort();

        function parseStatus(body) {
            const status = Object.create(null);
            for (const line of body.split(/\r?\n/)) {
                const equals = line.indexOf('=');
                if (equals > 0) status[line.slice(0, equals).trim().toLowerCase()] = line.slice(equals + 1).trim();
            }
            return status;
        }

        function renderMessage({ text, depth }) {
            const roll = RikkaExt.kv.get('last_roll'), count = noteKeys().length;
            const badges = [typeof roll?.total === 'number' ? '上次掷骰 ' + roll.total : '',
                count ? '笔记 ' + count : ''].filter(Boolean).join(' · ');
            return text.replace(statusBlocks(), (_, body) => {
                const status = parseStatus(body);
                const items = (status.items ?? '').split(',').map(item => item.trim()).filter(Boolean);
                const inventory = items.map(item => '<li>' + escapeHtml(item) + '</li>').join('');
                return '\n\n' + '```rikka-card\n' +
                    '<style>' +
                    '.rpg{padding:20px;border-radius:24px;background:var(--md-surface-container-high);color:var(--md-on-surface)}' +
                    '.rpg h2,.rpg p{margin:0 0 8px}.rpg small{color:var(--md-on-surface-variant)}' +
                    '.rpg .stats,.rpg .actions{display:flex;flex-wrap:wrap;gap:12px;margin-top:14px}' +
                    '.rpg .stat{flex:1;min-width:112px;display:grid;grid-template-columns:1fr auto;gap:4px}' +
                    '.rpg progress{grid-column:1/-1;width:100%}.rpg ul{display:flex;flex-wrap:wrap;gap:6px;padding:0}' +
                    '.rpg li,.rpg button{border:0;border-radius:999px;padding:8px 12px;list-style:none;' +
                    'background:var(--md-secondary-container);color:var(--md-on-secondary-container)}' +
                    '.rpg button:first-child{background:var(--md-primary);color:var(--md-on-primary)}' +
                    '</style><section class="rpg" data-depth="' + escapeHtml(depth) + '"><h2>' +
                    escapeHtml(status.name || '冒险者') + '</h2><small>' + escapeHtml(status.location || '未知地点') +
                    ' · 金币 ' + escapeHtml(status.gold || '0') + '</small><div class="stats">' +
                    meter('HP', status.hp, 'var(--md-primary)') + meter('MP', status.mp, 'var(--md-tertiary)') +
                    '</div>' + (inventory ? '<ul aria-label="物品">' + inventory + '</ul>' : '') +
                    (status.quest ? '<p>任务 · ' + escapeHtml(status.quest) + '</p>' : '') +
                    (badges ? '<small>' + escapeHtml(badges) + '</small>' : '') +
                    '<div class="actions">' +
                    '<button type="button" onclick="RikkaCard.compose(\'我检查一下当前物品。\')">检查物品</button>' +
                    '<button type="button" onclick="RikkaCard.requestSend(\'继续冒险。\')">继续冒险</button>' +
                    '<button type="button" onclick="RikkaCard.callExtension(\'sample-rpg-kit\', \'roll_dice\', { expr: \'1d20+3\' })' +
                    '.then(result => RikkaCard.toast(\'🎲 \' + result.total), err => RikkaCard.toast(String(err)))">🎲 本地掷骰</button>' +
                    '</div></section>\n' + '```' + '\n\n';
            });
        }

        function rollDice(input) {
            const expr = String(input ?? '').trim();
            const match = /^(\d{1,2})d(\d{1,4})([+-]\d{1,7})?$/i.exec(expr);
            if (!match) return { error: 'Expected NdM[+/-K], for example 2d6+3' };
            const count = Number(match[1]), sides = Number(match[2]), modifier = Number(match[3] || 0);
            if (count < 1 || count > 50 || sides < 2 || sides > 1000) return { error: 'Dice out of range' };
            const rolls = Array.from({ length: count }, () => Math.floor(Math.random() * sides) + 1);
            return { expr, rolls, modifier, total: rolls.reduce((sum, roll) => sum + roll, modifier) };
        }

        function manageNote(args) {
            const kv = RikkaExt.kv, { action, key, value } = args;
            if (action === 'list') return { keys: noteKeys().map(key => key.slice(notePrefix.length)) };
            if (typeof key !== 'string' || !key.trim() || key.length > 80 ||
                ['last_status', 'last_roll', '__proto__', 'prototype', 'constructor'].includes(key)) return { error: 'Invalid note key' };
            const storageKey = notePrefix + key;
            if (action === 'read') return { key, value: kv.get(storageKey) ?? null };
            if (action === 'delete') { kv.remove(storageKey); return { deleted: key }; }
            if (action === 'write' && typeof value === 'string') { kv.set(storageKey, value); return { saved: key }; }
            return { error: 'Expected read, write, list or delete' };
        }

        function runTool(toolName, args) {
            if (toolName === 'roll_dice') return rollDice(args.expr);
            if (toolName === 'rpg_note') return manageNote(args);
            return { error: 'Unknown RPG tool' };
        }

        function buildPrompt(ctx) {
            const kv = RikkaExt.kv, keys = noteKeys().slice(0, 8);
            return keys.length ? '[扩展笔记]\n' + keys.map(key =>
                '- ' + key.slice(notePrefix.length, notePrefix.length + 32) + ': ' + String(kv.get(key)).slice(0, 96)
            ).join('\n') : null;
        }

        function onAfterResponse({ text }) {
            let last;
            for (const match of text.matchAll(statusBlocks())) last = match[1];
            if (last === undefined) return;
            const status = parseStatus(last), summary = {};
            for (const key of ['name', 'location', 'gold', 'hp', 'mp', 'quest']) {
                if (status[key]) summary[key] = status[key].slice(0, 160);
            }
            RikkaExt.kv.set('last_status', summary);
            RikkaExt.log('已自动同步状态栏到 KV');
        }

        function saveRoll(expr) {
            const result = rollDice(expr);
            if (result.error) throw new Error(result.error);
            RikkaExt.kv.set('last_roll', result);
            return result;
        }

        function onCardAction(action, payload) {
            if (action === 'roll_dice') {
                const result = saveRoll(payload.expr);
                RikkaExt.log(result.expr + ' = ' + result.total);
                return result;
            }
            throw new Error('Unknown RPG card action');
        }

        function runCommand(name, args) {
            if (name === 'roll') {
                const result = saveRoll(args || '1d20');
                const modifier = result.modifier ? (result.modifier > 0 ? ' + ' : ' - ') + Math.abs(result.modifier) : '';
                return '🎲 ' + result.expr + ' = ' + result.total + '（明细：' + result.rolls.join(', ') + modifier + '）';
            }
            if (name === 'note') {
                const match = /^(list|read|write|delete)(?:\s+(\S+))?(?:\s+([\s\S]+))?$/.exec(args);
                if (!match) throw new Error('用法：list | read <key> | write <key> <value> | delete <key>');
                const [, action, key, value] = match;
                if ((action === 'list' && key) || (action !== 'write' && value)) throw new Error('笔记命令参数过多');
                const result = manageNote({ action, key, value });
                if (result.error) throw new Error(result.error);
                if (action === 'list') return result.keys.join('\n') || '没有笔记';
                if (action === 'read') return result.value == null ? '没有此笔记' : String(result.value);
                if (action === 'delete') return '已删除：' + result.deleted;
                return '已保存：' + result.saved;
            }
            throw new Error('Unknown RPG command');
        }
    """.trimIndent()
}
