// ==UserScript==
// @name         M3U8 链接捕获器（增强版）
// @namespace    local.m3u8.capture
// @version      2.6
// @description  深度嗅探 m3u8/mp4/mpd/flv 等媒体链接；自动解除 iframe sandbox 脚本限制 + 跨 iframe 汇总 + 未注入 iframe 一键新标签打开 + 按视频身份归并清晰度/CDN 变体，支持多时间段裁剪 + 一键复制 N_m3u8DL-RE / yt-dlp 命令
// @author       WorkBuddy
// @match        *://*/*
// @run-at       document-start
// @grant        GM_registerMenuCommand
// @grant        GM_setClipboard
// @grant        unsafeWindow
// ==/UserScript==

/**
 * 嗅探增强来源：cat-catch 2.7.4 search.js + Function.prototype.toString 双层伪装
 * 命令模板：m3u8/mpd → N_m3u8DL-RE（二进制合并 + 时间段裁剪）；mp4 等直链 → yt-dlp（download-sections）
 *
 * frame 注入说明：标准用户脚本元数据没有 @allFrames；TM/VM 默认注入所有 frame，只需别写 @noframes。
 * 通配 @match 会按每个 frame 的 URL 单独匹配，跨域 iframe 也能进；但 about:blank / srcdoc / blob: 不匹配。
 * Via 安卓受 WebView 限制不向 iframe 注入脚本（官方 issue #1146），加任何元数据都无效，
 * 这类宿主用面板「↗ 新标签打开」让 iframe 以顶层页面运行；Via iOS 需确认「inject to all frame」开关已开。
 */

(function () {
    'use strict';

    // ======================== 基础变量 ========================

    const w = typeof unsafeWindow !== 'undefined' ? unsafeWindow : window;
    const MAX_LINKS = 500;

    const MEDIA_EXTS = new Set(['m3u8', 'm3u', 'mpd', 'mp4', 'mp3', 'flv', 'm4a', 'webm', 'ts', 'key', 'm4s', 'mov', 'wav', 'ogg', 'aac', 'opus']);
    const DATA_URL_RE = /^data:(application|video|audio)\//i;
    const HEX_RE = /^[A-Fa-f0-9]+$/;
    const B64_RE = /^[A-Za-z0-9+/]+={0,2}$/;
    const M3U8_REGEX = /\.m3u8($|\?)/i;
    const MP4_REGEX = /\.mp4(\?|$)/i;
    const MPD_REGEX = /\.mpd($|\?)/i;
    // 分片 / 密钥文件：只折叠计数，不作为可下载链接进入主列表
    const SEG_EXTS = new Set(['ts', 'm4s', 'key']);

    const state = {
        sniffed: [],       // [{ url, ext, href, source, kind, hash, origin, hits, frame }]
        selectedUrl: null, // 当前选中生成命令的链接
        segments: [],      // 时间段 [{ start: "000030", end: "000130" }, ...]
        fileName: '',
        referer: '',
        dedup: new Set(),  // url 去重
        blobCache: new Map(), // 内容指纹 → 已生成的 blob 条目（跨钩子复用同一 objectURL）
        segCount: 0,       // 被折叠的分片数
        expanded: new Set(), // 已展开变体的组 key
        frames: new Set(),  // 已上报的子 frame URL（用于确认脚本是否注入 iframe）
        frameLinks: 0,      // 由 iframe 转发汇总来的链接数
        iframes: new Map(), // 页面里发现的 iframe 绝对地址（顶层 UI 可一键新标签打开）
        framePatched: 0     // 已解除 sandbox 脚本限制的 iframe 数
    };

    // 参考 cat-catch 2.7.4 catch.js setupIframeProcessing：
    // sandbox 不含 allow-scripts 时，iframe 内所有脚本（含用户脚本）都不执行，嗅探必然失效。
    // 'allow-scripts' = 只补脚本权限，保留站点其它限制（推荐）；'strip' = cat-catch 原版全删；'off' = 不处理
    const IFRAME_SANDBOX_MODE = 'allow-scripts';
    let rescanDOM = function () { }; // startDOMScan 赋值，供 hookHistory / UI 复用

    // 跨 frame 汇总协议：各 frame 各自执行一份脚本，tag 必须是固定常量，随机值无法对齐
    const MSG_TAG = '__m3u8capture_frame_v1';
    let IS_TOP = true;
    try { IS_TOP = (w.self === w.top); } catch (e) { }
    let hooks = {};

    // ======================== 工具函数 ========================

    function isUrl(str) {
        return typeof str === 'string' && (str.startsWith('http://') || str.startsWith('https://') || str.startsWith('//'));
    }
    function pcol() { return typeof location !== 'undefined' ? location.protocol : 'https:'; }

    function getExt(str) {
        if (typeof str !== 'string') return null;
        let s = str;
        if (s.startsWith('//')) s = pcol() + s;
        let u; try { u = new URL(s); } catch (e) { return null; }
        let ext = u.pathname.split('.');
        if (ext.length === 1) return null;
        ext = ext.pop().toLowerCase().split('?')[0];
        return MEDIA_EXTS.has(ext) ? ext : null;
    }

    function detectType(url, contentType) {
        if (MP4_REGEX.test(url)) return 'mp4';
        if (M3U8_REGEX.test(url)) return 'm3u8';
        if (MPD_REGEX.test(url)) return 'mpd';
        if (contentType) {
            if (/video\/mp4/i.test(contentType)) return 'mp4';
            if (/mpegurl/i.test(contentType)) return 'm3u8';
            if (/dash\+xml/i.test(contentType)) return 'mpd';
        }
        return null;
    }

    function arrayToBase64(data) {
        try {
            const u8 = new Uint8Array(data);
            let binary = '';
            for (let i = 0; i < u8.byteLength; i++) binary += String.fromCharCode(u8[i]);
            return typeof btoa === 'function' ? btoa(binary) : false;
        } catch (e) { return false; }
    }

    function escapeHtml(s) {
        return String(s || '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
    }
    function safeName(s) {
        return String(s || 'clip').replace(/[\s\\/:*?"<>|]/g, '');
    }
    // 有效文件名：去除非法字符后再截取到 60 字（用于生成命令 / 实际文件名）
    function safeNameShort(s) {
        return safeName(s).slice(0, 60);
    }
    function toHMS(str) {
        str = String(str || '').replace(/\D/g, '').padStart(6, '0');
        if (str.length !== 6) return null;
        return str.substring(0, 2) + ':' + str.substring(2, 4) + ':' + str.substring(4, 6);
    }

    // 内容指纹（FNV-1a 32bit）：跨钩子合并同一份播放列表
    function hashText(text) {
        const s = String(text || '').replace(/\r/g, '').trim();
        let h = 2166136261;
        for (let i = 0; i < s.length; i++) {
            h ^= s.charCodeAt(i);
            h = Math.imul(h, 16777619);
        }
        return (h >>> 0).toString(36);
    }

    // 严格播放列表判定：整段文本就是一个 m3u8，且含 HLS 标签 + 至少一行 URI。
    // 不要求 #EXT-X-ENDLIST（直播流没有）。
    function isPlaylistText(text) {
        if (typeof text !== 'string' || text.length < 20) return false;
        const t = text.replace(/^\s+/, '');
        if (!t.startsWith('#EXTM3U')) return false;
        if (!/^#EXT-X-(VERSION|TARGETDURATION|MEDIA-SEQUENCE|STREAM-INF|INF|KEY|MAP|DISCONTINUITY|ENDLIST|PLAYLIST-TYPE|INDEPENDENT-SEGMENTS)/m.test(t)) return false;
        return t.split('\n').some(function (line) {
            const s = line.trim();
            return s && s[0] !== '#' && /[./]/.test(s);
        });
    }

    function isMpdText(text) {
        return typeof text === 'string' && /<MPD[\s>]/.test(text) && /<\/MPD>/.test(text);
    }

    // ===== 视频身份分组：同一视频的清晰度 / 编码 / CDN 变体归为一组 =====
    // 变体段：清晰度、编码、长数字时间戳；域名与查询串整体忽略
    const VARIANT_SEG = /^(?:\d{3,4}p|4k|8k|h264|h265|hevc|av1|avc|cae_h264|cae_h265|\d{6,}|\d+x\d+)$/i;

    function variantGroupKey(url) {
        let pathname;
        try { pathname = decodeURIComponent(new URL(url).pathname); } catch (e) { return ''; }
        const parts = pathname.split('/').filter(Boolean);
        if (!parts.length) return '';
        const kept = parts.map(function (seg, i) {
            if (i === parts.length - 1) return seg.replace(/\.[a-z0-9]{2,5}$/i, '');
            return VARIANT_SEG.test(seg) ? '' : seg;
        }).filter(Boolean);
        const uniq = [];
        kept.forEach(function (s) { if (uniq[uniq.length - 1] !== s) uniq.push(s); });
        return uniq.join('/').toLowerCase();
    }

    function qualityOf(url) {
        let m = /[/=_-](\d{3,4})p(?=[/._?&-]|$)/i.exec(url);
        if (!m) m = /[?&](?:definition|quality|res|q)=(\d{3,4})/i.exec(url);
        return m ? parseInt(m[1], 10) : 0;
    }

    function sourceWeight(source) {
        if (/performance|fetch|xhr/i.test(source || '')) return 3;
        if (/dom$|postMessage|iframe/i.test(source || '')) return 2;
        return 1;
    }

    function buildGroups() {
        const groups = [];
        const byKey = new Map();
        state.sniffed.forEach(function (item) {
            if (item.kind === 'blob') return;
            const key = 'v::' + (variantGroupKey(item.url) || item.url.split('?')[0]);
            let g = byKey.get(key);
            if (!g) {
                g = { key: key, main: null, variants: [], blobCount: 0, blobOnly: false };
                byKey.set(key, g);
                groups.push(g);
            }
            g.variants.push(item);
        });
        // 内容副本归到 origin 相同的组，否则单独成组
        state.sniffed.forEach(function (item) {
            if (item.kind !== 'blob') return;
            const origin = (item.origin || '').split('?')[0];
            const g = origin && byKey.get('v::' + (variantGroupKey(origin) || origin));
            if (g) { g.blobCount++; return; }
            groups.push({ key: 'b::' + item.url, main: item, variants: [item], blobCount: 0, blobOnly: true });
        });
        groups.forEach(function (g) {
            if (g.blobOnly) return;
            g.variants.sort(function (a, b) {
                const d = qualityOf(b.url) - qualityOf(a.url);
                if (d) return d;
                const s = sourceWeight(b.source) - sourceWeight(a.source);
                if (s) return s;
                return a.url.length - b.url.length;
            });
            g.main = g.variants[0];
        });
        return groups;
    }

    // m3u8 相对路径补全
    function addBaseUrl(base, text) {
        const reKeyURL = /URI="(.*)"/;
        const lines = text.split('\n');
        let out = '';
        for (const ts of lines) {
            if (ts === '' || ts === ' ') continue;
            if (ts.includes('URI=')) {
                const m = reKeyURL.exec(ts);
                if (m && m[1] && !isUrl(m[1])) ts = ts.replace(reKeyURL, 'URI="' + base + m[1] + '"');
            }
            if (ts[0] !== '#' && !isUrl(ts)) {
                if (ts.startsWith('/')) {
                    const parts = base.split('/');
                    ts = parts[0] + '//' + parts[2] + ts;
                } else { ts = base + ts; }
            }
            out += ts + '\n';
        }
        return out;
    }

    function parseDataM3U8(text) {
        text = text.substring(text.indexOf('/') + 1);
        const mimes = ['vnd.apple.mpegurl', 'x-mpegurl', 'mpegurl'];
        const matched = mimes.find(t => text.toLowerCase().startsWith(t));
        if (!matched) return null;
        const rest = text.slice(matched.length + 1);
        const [prefix, data] = rest.split(/,(.+)/);
        return prefix.toLowerCase() === 'base64' ? atob(data) : rest;
    }

    // ======================== 去重入库 ========================

    function addMedia(url, ext, source, href, meta) {
        if (!url) return;
        // 相对路径补全
        if (typeof url === 'string' && !/^https?:/.test(url)) {
            if (url.startsWith('//')) url = pcol() + url;
            else if (!url.startsWith('blob:') && !url.startsWith('data:')) return;
        }
        const key = (ext || 'unknown') + '::' + url.split('?')[0];
        if (state.dedup.has(key)) return;
        state.dedup.add(key);
        // 分片不入主列表，只计数（同一 URL 只计一次）
        if (SEG_EXTS.has(ext)) { state.segCount++; return; }
        if (state.dedup.size > MAX_LINKS * 2) {
            // 定期清理避免内存膨胀
            const arr = Array.from(state.dedup);
            state.dedup.clear();
            for (let i = Math.floor(arr.length / 2); i < arr.length; i++) state.dedup.add(arr[i]);
        }
        const m = meta || {};
        const pageHref = href || (typeof location !== 'undefined' ? location.href : '');
        // 子 frame 各自持有独立 state，顶层面板看不到 → 主动把链接汇总到 top
        // blob:/data: 只在生成它的 frame 内有效，传出去了也用不了，直接跳过
        if (!IS_TOP && !/^(blob:|data:)/i.test(url)) {
            try {
                window.top.postMessage({
                    __mc: MSG_TAG,
                    url: url,
                    ext: ext || getExt(url) || 'm3u8',
                    href: pageHref,
                    frame: typeof location !== 'undefined' ? location.href : ''
                }, '*');
            } catch (e) { }
        }
        state.sniffed.push({
            url: url,
            ext: ext || getExt(url) || 'm3u8',
            href: pageHref || state.referer,
            source: source || '',
            kind: /^(blob:|data:)/i.test(url) ? 'blob' : 'real',
            hash: m.hash || '',
            origin: m.origin || '',
            frame: m.frame || '',
            hits: 1,
            time: Date.now()
        });
        render();
    }

    // key 嗅探已停用：EXT-X-KEY 由下载器自动处理，抓到的 16 字节片段几乎都是误报。
    // 保留空实现以维持各钩子的原有控制流（例如 16 字节响应直接 return）。
    function addKey() {}

    // ======================== findMedia：递归找媒体 ========================

    function findMedia(data, depth) {
        if (!data) return;
        depth = depth || 0;
        if (data instanceof Array && data.length === 16) {
            const allByte = data.every(v => typeof v === 'number' && v <= 256);
            if (allByte) { addKey(data, 'json'); return; }
        }
        if (data instanceof ArrayBuffer && data.byteLength === 16) {
            addKey(data, 'json'); return;
        }
        for (const k in data) {
            if (!data.hasOwnProperty(k)) continue;
            const v = data[k];
            if (typeof v === 'object' && v !== null) {
                if (v instanceof Array && v.length === 16) {
                    const allByte = v.every(x => typeof x === 'number' && x <= 256);
                    if (allByte) { addKey(v, 'json'); continue; }
                }
                if (depth <= 20) findMedia(v, depth + 1);
                continue;
            }
            if (typeof v === 'string') {
                const t = v.trim();
                if (isUrl(t)) {
                    const ext = getExt(t);
                    if (ext) addMedia(t.startsWith('//') ? pcol() + t : t, ext, 'json');
                    continue;
                }
                if (t.substring(0, 7).toUpperCase() === '#EXTM3U') {
                    toBlobAndEmit(t, 'm3u8'); continue;
                }
                if (DATA_URL_RE.test(t.substring(0, 17))) {
                    const text = parseDataM3U8(t);
                    text && toBlobAndEmit(text, 'm3u8'); continue;
                }
                if (t.toLowerCase().includes('urn:mpeg:dash:schema:mpd')) {
                    toBlobAndEmit(t, 'mpd'); continue;
                }
            }
        }
    }

    function isJSON(s) {
        if (typeof s === 'object' && s !== null) return s;
        if (typeof s !== 'string') return false;
        try { return JSON.parse(s); } catch (e) { return false; }
    }

    function fullM3u8(text) {
        return text.split('\n').some(line => line[0] !== '#' && isUrl(line));
    }

    // 所有内容型钩子的统一入口：严格校验 → 内容指纹去重 → 复用同一个 objectURL
    function toBlobAndEmit(text, ext, origin) {
        if (typeof text !== 'string' || !text) return;
        if (ext === 'mpd') {
            if (!isMpdText(text)) return;
        } else if (!isPlaylistText(text)) {
            return; // 不完整 / JSON 里夹带的一段文本，直接丢弃
        }
        const hash = hashText(text);
        const cached = state.blobCache.get(hash);
        if (cached) {
            cached.hits++;
            if (origin && !cached.origin) cached.origin = origin;
            return; // 不重绘：indexOf 等钩子高频命中时避免反复刷新 UI
        }

        let body = text;
        if (ext !== 'mpd') {
            body = body.split('\n').map(function (line) {
                return line.startsWith('//') ? pcol() + line : line;
            }).join('\n');
            if (!fullM3u8(body)) {
                // 相对路径按页面目录补全（含 EXT-X-KEY 的 URI）；补完仍无有效 URI 就丢弃
                try {
                    const base = w.location.href.split('/'); base.pop();
                    body = addBaseUrl(base.join('/') + '/', body);
                } catch (e) { /* ignore */ }
                if (!fullM3u8(body)) return;
            }
        }
        let url;
        try {
            url = URL.createObjectURL(new Blob([new TextEncoder('utf-8').encode(body)]));
        } catch (e) { return; }
        addMedia(url, ext, 'blob', origin, { hash: hash, origin: origin });
        const item = state.sniffed[state.sniffed.length - 1];
        if (item && item.hash === hash) state.blobCache.set(hash, item);
    }

    // ======================== 原生 API 劫持 ========================

    // 顶层 patch 让 Function.prototype.toString 双重伪装
    try {
        const __origToString = Function.prototype.toString;
        Function.prototype.toString = new Proxy(__origToString, {
            apply: function (target, thisArg, args) {
                if (thisArg && thisArg.__catNativeStr) return thisArg.__catNativeStr;
                return Reflect.apply(target, thisArg, args);
            }
        });
        Function.prototype.toString.__catPatched = true;
    } catch (e) { }

    function registerNativeStr(hooked, orig) {
        try { hooked.__catNativeStr = Function.prototype.toString.call(orig); } catch (e) { }
    }

    // -------- fetch --------
    function hookFetch() {
        const origFetch = w.fetch;
        if (!origFetch || origFetch.__catPatched) return;
        w.fetch = async function (input, init) {
            let response;
            try { response = await origFetch.apply(this, arguments); } catch (e) { throw e; }

            const clone = response.clone();
            const inputUrl = typeof input === 'object' && input ? input.url : input;
            // 1. 请求参数层面嗅探
            if (inputUrl && typeof inputUrl === 'string') {
                const ext = getExt(inputUrl);
                if (ext) addMedia(inputUrl.startsWith('//') ? pcol() + inputUrl : inputUrl, ext, 'fetch');
            }

            // 2. 响应体层面嗅探（clone 后读不影响原 response）
            clone.arrayBuffer().then(function (ab) {
                if (!ab) return;
                if (ab.byteLength === 16) { addKey(ab, 'fetch'); return; }
                let text = new TextDecoder().decode(ab);
                if (!text) return;
                const parsed = isJSON(text);
                if (parsed) { findMedia(parsed); return; }
                if (text.substring(0, 7).toUpperCase() === '#EXTM3U') {
                    const method = init && init.method ? init.method.toUpperCase() : 'GET';
                    if (method !== 'POST') {
                        const src = typeof inputUrl === 'string' ? inputUrl : '';
                        if (src) {
                            const base = src.split('/'); base.pop();
                            toBlobAndEmit(addBaseUrl(base.join('/') + '/', text), 'm3u8', src);
                        } else { toBlobAndEmit(text, 'm3u8', src); }
                        addMedia(src || '', 'm3u8', 'fetch-response');
                    } else { toBlobAndEmit(text, 'm3u8'); }
                    return;
                }
                if (DATA_URL_RE.test(text.substring(0, 17))) {
                    const t = parseDataM3U8(text);
                    t && toBlobAndEmit(t, 'm3u8');
                }
            }).catch(function () { });

            return response;
        };
        registerNativeStr(w.fetch, origFetch);
    }

    // -------- XHR --------
    function hookXHR() {
        if (!w.XMLHttpRequest || !w.XMLHttpRequest.prototype.open || w.XMLHttpRequest.prototype.open.__catPatched) return;
        const origOpen = w.XMLHttpRequest.prototype.open;
        w.XMLHttpRequest.prototype.open = function (method) {
            method = (method || 'GET').toUpperCase();
            const self = this;
            self.addEventListener('load', function () {
                try {
                    if (self.responseType === 'arraybuffer' && self.response && self.response.byteLength) {
                        if (self.response.byteLength === 16 || self.response.byteLength === 32) addKey(self.response, 'xhr');
                        const url = self.responseURL || self._url || '';
                        if (url && url.includes('.ts')) {
                            const ext = getExt(url);
                            if (ext) addMedia(url, ext, 'xhr');
                        }
                        return;
                    }
                    if (typeof self.response === 'object' && self.response !== null) {
                        findMedia(self.response); return;
                    }
                    if (typeof self.response !== 'string' || !self.response) return;

                    const responseURL = self.responseURL || '';
                    // 先 sniff URL 本身
                    if (responseURL) {
                        const ext = getExt(responseURL);
                        if (ext) addMedia(responseURL, ext, 'xhr');
                    }
                    // data URL base64 m3u8
                    if (DATA_URL_RE.test(self.response)) {
                        const t = parseDataM3U8(self.response);
                        t && toBlobAndEmit(t, 'm3u8'); return;
                    }
                    if (DATA_URL_RE.test(responseURL)) {
                        const t = parseDataM3U8(responseURL);
                        t && toBlobAndEmit(t, 'm3u8'); return;
                    }
                    // response 本身就是 URL
                    if (isUrl(self.response)) {
                        const ext = getExt(self.response);
                        if (ext) addMedia(self.response, ext, 'xhr'); return;
                    }
                    const upper = self.response.toUpperCase();
                    if (upper.includes('#EXTM3U')) {
                        if (self.response.substring(0, 7) === '#EXTM3U') {
                            if (method === 'GET' && responseURL) {
                                const base = responseURL.split('/'); base.pop();
                                toBlobAndEmit(addBaseUrl(base.join('/') + '/', self.response), 'm3u8', responseURL);
                            } else { toBlobAndEmit(self.response, 'm3u8', responseURL); }
                            return;
                        }
                        // m3u8 嵌在 JSON 里
                        if (isJSON(self.response)) {
                            findMedia(self.response);
                            if (method === 'GET' && responseURL) addMedia(responseURL, 'json', 'xhr');
                            return;
                        }
                    }
                    const parsed = isJSON(self.response);
                    if (parsed) findMedia(parsed);
                } catch (e) { }
            });
            return origOpen.apply(this, arguments);
        };
        registerNativeStr(w.XMLHttpRequest.prototype.open, origOpen);
    }

    // -------- JSON.parse --------
    function hookJSONParse() {
        const orig = JSON.parse;
        JSON.parse = function () {
            const data = orig.apply(this, arguments);
            findMedia(data);
            return data;
        };
        registerNativeStr(JSON.parse, orig);
    }

    // -------- TextDecoder.decode --------
    function hookTextDecoder() {
        if (typeof w.TextDecoder === 'undefined' || !w.TextDecoder.prototype.decode || w.TextDecoder.prototype.decode.__catPatched) return;
        const orig = w.TextDecoder.prototype.decode;
        w.TextDecoder.prototype.decode = function () {
            const result = orig.apply(this, arguments);
            if (isPlaylistText(result)) toBlobAndEmit(result, 'm3u8');
            return result;
        };
        registerNativeStr(w.TextDecoder.prototype.decode, orig);
    }

    // -------- String --------
    function hookString() {
        const origIndexOf = String.prototype.indexOf;
        String.prototype.indexOf = function (searchValue) {
            const out = origIndexOf.apply(this, arguments);
            if (searchValue === '#EXTM3U' && out !== -1) {
                // 从命中位置截取，避免把整个 JSON / 页面文本灌成 blob
                const frag = String(this).slice(out);
                if (isPlaylistText(frag)) toBlobAndEmit(frag, 'm3u8');
            }
            return out;
        };
        registerNativeStr(String.prototype.indexOf, origIndexOf);

        // fromCharCode 代理 —— 逐字符拼接 m3u8 / 检测 32 位 hex key
        const origFCC = String.fromCharCode;
        let m3u8Buf = '';
        String.fromCharCode = new Proxy(origFCC, {
            apply: function (target, thisArg, args) {
                const data = Reflect.apply(target, thisArg, args);
                if (data.length < 7) return data;
                if (data.substring(0, 7) === '#EXTM3U' || data.includes('#EXTINF:')) {
                    m3u8Buf += data;
                    if (m3u8Buf.includes('#EXT-X-ENDLIST')) {
                        toBlobAndEmit(m3u8Buf.split('#EXT-X-ENDLIST')[0] + '#EXT-X-ENDLIST', 'm3u8');
                        m3u8Buf = '';
                    }
                    return data;
                }
                const key = data.replaceAll('\u0010', '');
                if (key.length === 32 && HEX_RE.test(key)) {
                    addKey(key, 'fromCharCode');
                }
                return data;
            }
        });
        try { String.fromCharCode.__catNativeStr = Function.prototype.toString.call(origFCC); } catch (e) { }
    }

    // -------- Array --------
    function hookArray() {
        const origSlice = Array.prototype.slice;
        Array.prototype.slice = function (start, end) {
            const data = origSlice.apply(this, arguments);
            if (end === 16 && this.length === 32) {
                let allNum = true;
                for (const item of data) { if (typeof item !== 'number' || item > 255) { allNum = false; break; } }
                if (allNum) addKey(data, 'arraySlice');
            }
            return data;
        };
        registerNativeStr(Array.prototype.slice, origSlice);

        const origJoin = Array.prototype.join;
        Array.prototype.join = function () {
            const data = origJoin.apply(this, arguments);
            if (typeof data !== 'string') return data;
            if (data.substring(0, 7).toUpperCase() === '#EXTM3U') {
                toBlobAndEmit(data, 'm3u8');
            }
            if (data.length === 24 && B64_RE.test(data)) addKey(data, 'arrayJoin');
            return data;
        };
        registerNativeStr(Array.prototype.join, origJoin);
    }

    // -------- btoa / atob / escape --------
    function hookBtoaAtob() {
        if (typeof w.btoa === 'function') {
            const orig = w.btoa;
            w.btoa = function (data) {
                const b64 = orig.apply(this, arguments);
                if (b64.length === 24 && b64.substring(22, 24) === '==') addKey(b64, 'btoa');
                if (data && data.substring(0, 7).toUpperCase() === '#EXTM3U') toBlobAndEmit(data, 'm3u8');
                return b64;
            };
            registerNativeStr(w.btoa, orig);
        }
        if (typeof w.atob === 'function') {
            const orig = w.atob;
            w.atob = function (b64) {
                const data = orig.apply(this, arguments);
                if (b64.length === 24 && b64.substring(22, 24) === '==') addKey(b64, 'atob');
                if (data && data.substring(0, 7).toUpperCase() === '#EXTM3U') toBlobAndEmit(data, 'm3u8');
                if (data && data.endsWith('</MPD>')) toBlobAndEmit(data, 'mpd');
                return data;
            };
            registerNativeStr(w.atob, orig);
        }
        if (typeof w.escape === 'function') {
            const orig = w.escape;
            w.escape = function (str) {
                if (str && str.length === 24 && str.substring(22, 24) === '==') addKey(str, 'escape');
                return orig.apply(this, arguments);
            };
            registerNativeStr(w.escape, orig);
        }
    }

    // -------- TypedArray + DataView --------
    function hookTypedArray() {
        ['Uint8Array', 'Uint16Array', 'Uint32Array'].forEach(function (name) {
            if (typeof w[name] !== 'function' || w[name].__catPatched) return;
            const orig = w[name];
            w[name] = new Proxy(orig, {
                construct: function (target, args) {
                    const isArr = Array.isArray(args[0]) && args[0].length === 16;
                    const isAB = args[0] instanceof ArrayBuffer && args[0].byteLength === 16;
                    const instance = new orig(...args);
                    if (isArr || isAB) addKey(args[0], 'typedArray');
                    else if (instance.buffer && instance.buffer.byteLength === 16) {
                        // 转换为统一 16 字节 Uint8Array
                        if (name === 'Uint32Array') {
                            const out = new Uint8Array(16);
                            for (let i = 0; i < 4; i++) {
                                out[i * 4] = (instance[i] >>> 24) & 0xff;
                                out[i * 4 + 1] = (instance[i] >>> 16) & 0xff;
                                out[i * 4 + 2] = (instance[i] >>> 8) & 0xff;
                                out[i * 4 + 3] = instance[i] & 0xff;
                            }
                            addKey(out.buffer, 'typedArray');
                        } else if (name === 'Uint16Array') {
                            const out = new Uint8Array(16);
                            for (let i = 0; i < 8; i++) {
                                out[i * 2] = (instance[i] >>> 8) & 0xff;
                                out[i * 2 + 1] = instance[i] & 0xff;
                            }
                            addKey(out.buffer, 'typedArray');
                        } else {
                            addKey(instance.buffer, 'typedArray');
                        }
                    }
                    return instance;
                }
            });
            try { w[name].toString = function () { return Function.prototype.toString.call(orig); }; } catch (e) { }
        });

        // subarray
        ['Int8Array', 'Uint8Array'].forEach(function (name) {
            if (typeof w[name] === 'undefined' || !w[name].prototype || !w[name].prototype.subarray) return;
            const orig = w[name].prototype.subarray;
            if (orig.__catPatched) return;
            w[name].prototype.subarray = function () {
                const data = orig.apply(this, arguments);
                if (data.byteLength === 16) {
                    const u8 = new Uint8Array(data);
                    const valid = Array.from(u8).every(x => typeof x === 'number' && x <= 255);
                    if (valid) addKey(u8.buffer, 'subarray');
                }
                return data;
            };
            registerNativeStr(w[name].prototype.subarray, orig);
        });

        // DataView
        if (typeof w.DataView === 'function' && !w.DataView.__catPatched) {
            const orig = w.DataView;
            w.DataView = function () {
                const instance = new orig(...arguments);
                ['setInt8', 'setUint8', 'setInt16', 'setUint16', 'setInt32', 'setUint32'].forEach(function (m) {
                    if (typeof instance[m] !== 'function') return;
                    const origM = instance[m];
                    instance[m] = function () {
                        const r = origM.apply(this, arguments);
                        if (this.byteLength === 16) addKey(this.buffer, 'dataView');
                        return r;
                    };
                });
                if (instance.byteLength === 16 && instance.buffer && instance.buffer.byteLength === 16) addKey(instance.buffer, 'dataView');
                if (instance.byteLength === 32) addKey(instance.buffer.slice(0, 16), 'dataView');
                return instance;
            };
            w.DataView.toString = function () { return Function.prototype.toString.call(orig); };
        }
    }

    // ======================== Performance + DOM + History + postMessage ========================

    function startPerformanceScan() {
        if (!w.performance || typeof PerformanceObserver === 'undefined') return;
        try {
            performance.getEntriesByType('resource').forEach(function (entry) {
                const ext = getExt(entry.name);
                if (ext) addMedia(entry.name, ext, 'performance');
            });
            const ob = new PerformanceObserver(function (list) {
                list.getEntries().forEach(function (entry) {
                    const ext = getExt(entry.name);
                    if (ext) addMedia(entry.name, ext, 'performance');
                });
            });
            ob.observe({ entryTypes: ['resource'] });
        } catch (e) { }
    }

    // 解除 iframe 的 sandbox 脚本限制：clone + replace 会触发重新加载，宿主才有机会注入脚本
    function processIframe(el) {
        if (!IS_TOP || IFRAME_SANDBOX_MODE === 'off') return;
        if (!el || el.nodeName !== 'IFRAME' || !el.hasAttribute) return;
        if (el.__mcFramePatched) return;
        el.__mcFramePatched = true;
        if (!el.hasAttribute('sandbox')) return;
        const val = String(el.getAttribute('sandbox') || '');
        if (/\ballow-scripts\b/i.test(val)) return;   // 已允许脚本，无需动它
        try {
            const clone = el.cloneNode(true);
            if (IFRAME_SANDBOX_MODE === 'strip') clone.removeAttribute('sandbox');
            else clone.setAttribute('sandbox', (val.trim() + ' allow-scripts').trim());
            clone.__mcFramePatched = true;
            if (el.parentNode) {
                el.parentNode.replaceChild(clone, el);
                state.framePatched++;
            }
        } catch (e) { }
    }

    // 解析 iframe 的真实绝对地址：相对路径 / 协议相对 / srcdoc / about:blank
    function frameAbsUrl(el) {
        // srcdoc 的 URL 继承父页面，列出来没有意义
        if (el.hasAttribute && el.hasAttribute('srcdoc')) return '';
        const raw = String((el.getAttribute && el.getAttribute('src')) || '').trim();
        if (raw && !/^(about:blank|javascript:|data:|blob:)/i.test(raw)) {
            try { return new URL(raw, location.href).href; } catch (e) { }
        }
        // srcdoc / about:blank 同域时可读最终地址；跨域访问会抛 SecurityError
        try {
            const href = el.contentWindow && el.contentWindow.location.href;
            if (href && /^https?:/i.test(href)) return href;
        } catch (e) { }
        return '';
    }

    function scanIframes() {
        if (!IS_TOP || typeof document === 'undefined' || !document.querySelectorAll) return;
        let added = 0;
        const before = state.framePatched;
        try {
            // 先解除 sandbox（会替换节点），再重新取列表收集地址
            document.querySelectorAll('iframe').forEach(processIframe);
            document.querySelectorAll('iframe').forEach(function (el) {
                const url = frameAbsUrl(el);
                if (!url || state.iframes.has(url)) return;
                const ext = getExt(url);
                state.iframes.set(url, { url: url, ext: ext || '' });
                added++;
                if (ext) addMedia(url, ext, 'iframeSrc');
            });
        } catch (e) { }
        if (added || state.framePatched > before) render();
    }

    // 宿主不给 iframe 注入脚本时，让用户一键把该 frame 作为顶层页面打开
    function openFrameTab(url) {
        let tab = null;
        try { tab = window.open(url, '_blank'); } catch (e) { }
        if (tab) {
            toast('已新开标签页；在那边点 📺 面板复制命令');
        } else {
            copyToClipboard(url).then(function (ok) {
                toast(ok ? '弹窗被拦截，地址已复制，新建标签页粘贴即可' : '弹窗被拦截，请手动复制地址');
            });
        }
    }

    function startDOMScan() {
        const scanNow = function () {
            const doc = typeof document !== 'undefined' ? document : null;
            if (!doc) return;
            doc.querySelectorAll('video[src], source[src]').forEach(function (el) {
                let src = el.getAttribute('src') || el.currentSrc || '';
                if (!src || src.startsWith('blob:')) return;
                let ext = getExt(src);
                if (ext) addMedia(src, ext, 'dom');
            });
            // 收集 iframe 地址（列表展示 + 未注入时一键新标签打开）
            scanIframes();
            // 内联 script 正则扫描
            doc.querySelectorAll('script:not([src])').forEach(function (script) {
                if (!script.textContent) return;
                const re = /["']((?:(?:https?:)?\/\/)?[^"'\s]*?\.(?:m3u8|mp4|flv|m3u|mpd|webm|ts|m4s)(?:\?[^"'\s]*)?)["']/gi;
                let match;
                while ((match = re.exec(script.textContent)) !== null) {
                    let url = (match[1] || match[0] || '').replace(/['"]/g, '').trim();
                    if (!url) continue;
                    if (url.startsWith('//')) url = pcol() + url;
                    else if (!/^https?:/.test(url)) continue;
                    addMedia(url, getExt(url) || 'm3u8', 'domScript');
                }
            });
        };
        rescanDOM = scanNow;
        scanNow();
        try {
            const mo = new MutationObserver(function () { scanNow(); });
            // document-start 就挂 documentElement，才能赶上最早插入的 iframe
            const opts = { childList: true, subtree: true, attributes: true, attributeFilter: ['src', 'sandbox'] };
            const root = document.documentElement || document.body;
            if (root) mo.observe(root, opts);
            else document.addEventListener('DOMContentLoaded', function () {
                if (document.documentElement) mo.observe(document.documentElement, opts);
            }, { once: true });
        } catch (e) { }
    }

    function hookHistory() {
        try {
            ['pushState', 'replaceState'].forEach(function (type) {
                const orig = history[type];
                history[type] = function () {
                    const rv = orig.apply(this, arguments);
                    state.referer = location.href;
                    rescanDOM();
                    window.dispatchEvent(new Event(type));
                    return rv;
                };
            });
        } catch (e) { }
    }

    function hookPostMessage() {
        // 顶层：汇总各子 frame（含多层嵌套）转发来的链接与心跳
        if (IS_TOP) {
            window.addEventListener('message', function (ev) {
                const d = ev.data;
                if (!d || typeof d !== 'object' || d.__mc !== MSG_TAG || ev.source === window) return;
                if (d.frame) state.frames.add(d.frame);
                if (d.hello) { render(); return; }
                if (typeof d.url !== 'string' || !/^https?:/i.test(d.url)) return;
                state.frameLinks++;
                // ext 以 URL 推断为准，避免子 frame 传来的值被误判成分片
                addMedia(d.url, getExt(d.url) || d.ext, 'iframe', d.href || d.frame, { frame: d.frame });
            }, true);
        }
        // 站内 postMessage / 播放器跨域通信里夹带的 URL（各 frame 都监听）
        window.addEventListener('message', function (ev) {
            const d = ev.data;
            if (!d) return;
            if (typeof d === 'string') {
                const ext = getExt(d);
                if (ext) addMedia(d, ext, 'postMessage');
            } else if (typeof d === 'object' && d.__mc !== MSG_TAG && typeof d.url === 'string') {
                const ext = getExt(d.url);
                if (ext) addMedia(d.url, ext, 'postMessage');
            }
        }, true);

        // 顶层点「清空」时，子 frame 同步重置自己的去重表
        if (!IS_TOP) {
            window.addEventListener('message', function (ev) {
                const d = ev.data;
                if (d && d.__mc === MSG_TAG && d.reset) {
                    state.dedup.clear(); state.blobCache.clear();
                    state.sniffed = []; state.segCount = 0;
                }
            }, true);
        }
    }

    // ======================== 命令生成 ========================

    const UA_PC = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

    // ===== 命令模板配置（按需修改）=====
    const DL_ROOT = '~/storage/downloads';   // 安卓下载根目录
    const RE_BIN = '~/test/N_m3u8DL-RE';     // N_m3u8DL-RE 可执行文件
    const YTDLP_BIN = '~/yt-dlp';            // yt-dlp 可执行文件
    const CONT = ' ' + String.fromCharCode(92); // 行尾续行符（空格 + 反斜杠）

    function buildCommand() {
        if (!state.selectedUrl) return '// 请先选择一个链接';
        let url = state.selectedUrl;
        let item = state.sniffed.find(x => x.url.split('?')[0] === url.split('?')[0]);
        let ext = item ? item.ext : getExt(url) || 'm3u8';

        // blob:/data: 只在当前标签页有效，命令行下载器访问不了 → 回退到同源真实 URL
        if (/^(blob:|data:)/i.test(url)) {
            const origin = (item && item.origin || '').split('?')[0];
            const real = state.sniffed.find(function (x) {
                return x.kind === 'real' && origin && x.url.split('?')[0] === origin;
            }) || state.sniffed.find(function (x) {
                return x.kind === 'real' && item && item.hash && x.hash === item.hash;
            });
            if (real) {
                url = real.url;
                item = real;              // Referer 也要跟着回退到真实链接所在页面
                ext = real.ext || ext;
            } else {
                return [
                    '// ⚠️ 选中的是浏览器内 blob 链接，命令行下载器无法访问。',
                    '// 请在「链接」tab 选择带 🌐 标记的真实 URL。',
                    '// 若只有内容副本：把 m3u8 文本存为本地文件，再加 --base-url <原始目录> 交给 N_m3u8DL-RE。'
                ].join(String.fromCharCode(10));
            }
        }
        // 链接来自 iframe 时，Referer 必须是 iframe 页面 URL；用顶层 URL 会被 403 拒绝
        const ref = (item && item.href) || state.referer || (typeof location !== 'undefined' ? location.href : '');
        const ua = navigator.userAgent.replace(/"/g, '') || UA_PC;
        const name = safeNameShort(state.fileName || (typeof document !== 'undefined' ? safeName(document.title) : 'clip'));
        const dir = DL_ROOT + '/' + name;
        const isHLS = ext === 'm3u8' || ext === 'm3u' || ext === 'mpd';

        // 没填时间段 → 补一个空段 = 整段下载
        let segs = state.segments.slice();
        if (!segs.some(s => s.start || s.end)) segs = [{ start: '', end: '' }];

        const lines = ['mkdir -p ' + dir];

        segs.forEach(function (seg, i) {
            const idx = String(i + 1).padStart(2, '0');
            const s = toHMS(seg.start);
            const e = toHMS(seg.end);
            const ranged = !!(seg.start && seg.end && s && e);
            lines.push('# ===== 第 ' + (i + 1) + ' 段 =====');

            if (isHLS) {
                // m3u8 / mpd：二进制合并 + 允许缺片 + 时间段裁剪
                const cmd = [
                    RE_BIN + ' "' + url + '" -H "User-Agent: ' + ua + '" -H "Referer: ' + ref + '"' + CONT,
                    '--thread-count 8 --download-retry-count 5 --log-level info --auto-select' + CONT,
                    '--binary-merge --check-segments-count false' + CONT,
                    '--tmp-dir ' + dir + '/.tmp --save-dir ' + dir + CONT
                ];
                const tail = [];
                if (ranged) tail.push('--custom-range "' + s + '-' + e + '"');
                tail.push('--save-name "' + name + idx + '"');
                cmd.push(tail.join(' '));
                lines.push(cmd.join('\n'));
            } else {
                // mp4 等直链：yt-dlp 时间段裁剪（需 ffmpeg）
                const cmd = [
                    YTDLP_BIN + ' "' + url + '" --add-headers "User-Agent: ' + ua + '" --add-headers "Referer: ' + ref + '"' + CONT,
                    '--no-playlist --merge-output-format mp4' + CONT
                ];
                if (ranged) cmd.push('--download-sections "*' + s + '-' + e + '"' + CONT);
                cmd.push('-o ' + dir + '/' + name + idx + '.%(ext)s');
                lines.push(cmd.join('\n'));
            }
            lines.push('');
        });

        while (lines.length && lines[lines.length - 1] === '') lines.pop();
        return lines.join('\n');
    }

    // ======================== 剪贴板 ========================

    function copyToClipboard(text) {
        return new Promise(function (resolve) {
            if (navigator.clipboard && navigator.clipboard.writeText && window.isSecureContext) {
                navigator.clipboard.writeText(text).then(function () { resolve(true); }, function () { fallbackCopy(text, resolve); });
            } else if (typeof GM_setClipboard === 'function') {
                try { GM_setClipboard(text); resolve(true); } catch (e) { resolve(false); }
            } else {
                fallbackCopy(text, resolve);
            }
        });
    }
    function fallbackCopy(text, resolve) {
        const ta = document.createElement('textarea');
        ta.value = text;
        ta.style.cssText = 'position:fixed;left:-9999px;top:-9999px;opacity:0';
        document.body.appendChild(ta);
        ta.select();
        try { document.execCommand('copy'); resolve(true); } catch (e) { resolve(false); }
        ta.remove();
    }

    function downloadTxt(content, filename) {
        try {
            const blob = new Blob([content], { type: 'text/plain' });
            const a = document.createElement('a');
            a.href = URL.createObjectURL(blob);
            a.download = filename;
            a.style.display = 'none';
            document.body.appendChild(a);
            a.click();
            a.remove();
            setTimeout(function () { URL.revokeObjectURL(a.href); }, 1000);
        } catch (e) {
            copyToClipboard(content).then(function () { toast('下载失败，已复制到剪贴板'); });
        }
    }

    // ======================== UI ========================

    let badge, panel, listEl, segList, cmdBox, tabBadge;
    let currentTab = 0;
    let toastTimer;
    const TOTAL = 3;

    function toast(msg) {
        let el = document.getElementById('__mc_toast');
        if (!el) {
            el = document.createElement('div');
            el.id = '__mc_toast';
            el.style.cssText = 'position:fixed;bottom:70px;right:16px;z-index:2147483647;'
                + 'background:#1f2937;color:#fff;padding:6px 12px;border-radius:6px;font:13px sans-serif;transition:opacity .15s';
            document.body.appendChild(el);
        }
        el.textContent = msg;
        el.style.display = 'block';
        el.style.opacity = '1';
        clearTimeout(toastTimer);
        toastTimer = setTimeout(function () { el.style.opacity = '0'; setTimeout(function () { el.style.display = 'none'; }, 200); }, 1500);
    }

    function buildUI() {
        // Badge
        badge = document.createElement('div');
        badge.id = '__mc_badge';
        badge.style.cssText = 'position:fixed;bottom:16px;right:16px;z-index:2147483646;'
            + 'background:#2563eb;color:#fff;border-radius:20px;padding:8px 14px;'
            + 'font:13px/1.2 sans-serif;cursor:pointer;box-shadow:0 2px 8px rgba(0,0,0,.2);user-select:none;display:flex;align-items:center;gap:6px';
        badge.innerHTML = '<span>📺 m3u8</span><span id="__mc_count" style="font-weight:bold">0</span>';
        badge.onclick = function () { panel.style.display = panel.style.display === 'none' ? 'block' : 'none'; };
        document.body.appendChild(badge);

        // Panel
        panel = document.createElement('div');
        panel.style.cssText = 'position:fixed;bottom:56px;right:16px;z-index:2147483646;'
            + 'width:min(560px,92vw);max-height:72vh;display:none;'
            + 'background:#fff;color:#111;border:1px solid #d1d5db;border-radius:8px;overflow:hidden;'
            + 'box-shadow:0 4px 20px rgba(0,0,0,.18);font:12px/1.5 sans-serif;display:flex;flex-direction:column';
        panel.innerHTML = ''
            + '<div style="display:flex;border-bottom:1px solid #e5e7eb;background:#f9fafb">'
            + '<button data-tab="0" class="__mc_tab active">🔗 链接 <span id="__mc_t0" class="__mc_tcnt">0</span></button>'
            + '<button data-tab="1" class="__mc_tab">⏱ 时间段 <span id="__mc_t1" class="__mc_tcnt"></span></button>'
            + '<button data-tab="2" class="__mc_tab">⚡ 生成命令</button>'
            + '<button id="__mc_close" title="关闭" style="margin-left:auto;border:none;background:transparent;cursor:pointer;padding:0 10px;color:#6b7280">×</button>'
            + '</div>'
            + '<div id="__mc_content" style="flex:1;overflow:auto;padding:10px"></div>';
        const tabStyle = 'border:none;background:transparent;padding:8px 10px;cursor:pointer;font:inherit;color:#6b7280;border-bottom:2px solid transparent;transition:all';
        const tabActive = 'color:#2563eb;border-bottom-color:#2563eb';
        const styleTag = document.createElement('style');
        styleTag.textContent = '.__mc_tab{' + tabStyle + '}.__mc_tab.active{' + tabActive + '} .__mc_tcnt{background:#e5e7eb;border-radius:8px;padding:0 6px;font-size:10px;margin-left:2px}';
        panel.appendChild(styleTag);
        document.body.appendChild(panel);

        // Bindings
        panel.querySelectorAll('.__mc_tab').forEach(function (btn) {
            btn.addEventListener('click', function () { switchTab(parseInt(btn.dataset.tab)); });
        });
        panel.querySelector('#__mc_close').addEventListener('click', function () { panel.style.display = 'none'; });

        render();
    }

    function switchTab(idx) {
        currentTab = idx;
        panel.querySelectorAll('.__mc_tab').forEach(function (b, i) {
            b.classList.toggle('active', i === idx);
        });
        const content = panel.querySelector('#__mc_content');
        content.innerHTML = '';
        if (idx === 0) renderTab0(content);
        else if (idx === 1) renderTab1(content);
        else renderTab2(content);
    }

    // iframe 地址区：即使一条链接都没抓到，也要能看到「该开哪个标签页」
    function renderFrameBox(content) {
        if (!IS_TOP || !state.iframes.size) return;
        const box = document.createElement('div');
        box.style.cssText = 'margin-bottom:8px;padding:8px;background:#f0f9ff;border:1px solid #bae6fd;border-radius:6px;max-height:190px;overflow:auto';
        const title = document.createElement('div');
        title.style.cssText = 'font-weight:600;color:#075985;margin-bottom:4px;font-size:11px';
        title.textContent = '🪟 页面里的 iframe（' + state.iframes.size + '）'
            + (state.framePatched ? ' · 🔓 已解除 ' + state.framePatched + ' 个 sandbox 限制' : '');
        box.appendChild(title);
        const hint = document.createElement('div');
        hint.style.cssText = 'font-size:10px;color:#0369a1;margin-bottom:6px;line-height:1.4';
        hint.textContent = '已自动为 sandbox iframe 补 allow-scripts。⚠️ 仍表示宿主不按 frame 注入脚本；点「↗ 新标签打开」→ 脚本以顶层身份注入，在新页面 📺 面板里生成命令。';
        box.appendChild(hint);
        const btnCss = 'border:1px solid #7dd3fc;background:#fff;color:#075985;border-radius:4px;cursor:pointer;padding:2px 8px;font:11px sans-serif';
        // 疑似播放器的排前面，免得被广告 iframe 淹没
        const list = Array.from(state.iframes.values()).sort(function (a, b) {
            const score = function (r) {
                return (r.ext ? 2 : 0) + (/player|embed|video|play|m3u8|live/i.test(r.url) ? 1 : 0);
            };
            return score(b) - score(a);
        });
        list.forEach(function (rec) {
            const injected = Array.from(state.frames).some(function (f) {
                return f.split('?')[0] === rec.url.split('?')[0];
            });
            const row = document.createElement('div');
            row.style.cssText = 'display:flex;align-items:center;gap:6px;flex-wrap:wrap;margin-top:4px;padding-top:4px;border-top:1px solid #e0f2fe';
            row.innerHTML = '<span style="font-size:10px;padding:1px 5px;border-radius:3px;white-space:nowrap;background:'
                + (injected ? '#dcfce7;color:#166534">✅ 已注入' : '#fef3c7;color:#92400e">⚠️ 未注入') + '</span>'
                + '<span style="flex:1;min-width:140px;word-break:break-all;font:10px monospace;color:#0c4a6e">' + escapeHtml(rec.url) + '</span>';
            const open = document.createElement('button');
            open.textContent = '↗ 新标签打开';
            open.style.cssText = btnCss;
            open.addEventListener('click', function () { openFrameTab(rec.url); });
            row.appendChild(open);
            const copy = document.createElement('button');
            copy.textContent = '📋 地址';
            copy.style.cssText = btnCss;
            copy.addEventListener('click', function () {
                copyToClipboard(rec.url).then(function (ok) { toast(ok ? 'iframe 地址已复制' : '复制失败'); });
            });
            row.appendChild(copy);
            box.appendChild(row);
        });
        content.appendChild(box);
    }

    function renderTab0(content) {
        renderFrameBox(content);
        if (state.sniffed.length === 0) {
            const empty = document.createElement('div');
            empty.style.cssText = 'text-align:center;padding:20px;color:#6b7280';
            empty.innerHTML = '等待嗅探视频资源...<br>播放一下视频页面，或打开开发者工具看看<br>'
                + '<button id="__mc_rescan" style="margin-top:10px;padding:6px 12px;background:#2563eb;color:#fff;border:none;border-radius:4px;cursor:pointer">🔄 重新扫描</button>';
            content.appendChild(empty);
            empty.querySelector('#__mc_rescan').addEventListener('click', function () {
                const ext = getExt((typeof location !== 'undefined' ? location.href : ''));
                if (ext) addMedia(location.href, ext, 'manual');
                scanIframes();
                startDOMScan();
                startPerformanceScan();
                render();
            });
            return;
        }
        const frag = document.createDocumentFragment();
        const groups = buildGroups();
        // 头部统计
        const head = document.createElement('div');
        head.style.cssText = 'display:flex;justify-content:space-between;align-items:center;margin-bottom:8px';
        head.innerHTML = '<span style="font-weight:600">🎬 ' + groups.length + ' 个视频'
            + ' <span style="font-weight:400;color:#6b7280">/ ' + state.sniffed.length + ' 条链接</span>'
            + (state.segCount ? ' | 🧱 折叠 ' + state.segCount + ' 个分片' : '')
            + (state.frames.size ? ' | 🪟 ' + state.frames.size + ' 个 iframe / ' + state.frameLinks + ' 条转发' : '')
            + '</span>'
            + '<button id="__mc_clear" style="border:1px solid #d1d5db;background:#f9fafb;border-radius:4px;cursor:pointer;padding:2px 8px">清空</button>';
        head.querySelector('#__mc_clear').addEventListener('click', function () {
            state.sniffed = []; state.dedup.clear(); state.blobCache.clear(); state.expanded.clear();
            state.segCount = 0; state.selectedUrl = null; state.segments = []; state.frameLinks = 0;
            // 子 frame 各自持有去重表，不通知的话已抓过的链接不会重发
            try {
                for (let i = 0; i < window.frames.length; i++) {
                    window.frames[i].postMessage({ __mc: MSG_TAG, reset: true }, '*');
                }
            } catch (e) { }
            render();
        });
        frag.appendChild(head);
        frag.appendChild(document.createElement('hr'));

        // 按视频身份分组：主链接 = 最高清晰度，其余变体可展开切换
        groups.forEach(function (g) {
            const item = g.main;
            const isBlob = g.blobOnly;
            const q = qualityOf(item.url);
            const sel = g.variants.some(function (x) {
                return state.selectedUrl && state.selectedUrl.split('?')[0] === x.url.split('?')[0];
            });
            const badge = isBlob
                ? '<span style="background:#fef3c7;color:#92400e;border-radius:3px;padding:1px 5px;font-size:10px;margin-right:4px">🧩 内容副本</span>'
                : '<span style="background:#dcfce7;color:#166534;border-radius:3px;padding:1px 5px;font-size:10px;margin-right:4px">🌐 真实链接</span>';
            const row = document.createElement('div');
            row.style.cssText = 'border-top:1px solid #eee;padding:6px 0;word-break:break-all;display:flex;flex-direction:column;gap:4px';
            row.innerHTML = ''
                + '<div style="color:' + (sel ? '#2563eb' : (isBlob ? '#9ca3af' : '#374151')) + ';font-weight:' + (sel ? 'bold' : 'normal') + '">'
                + '<span style="background:#dbeafe;color:#1d4ed8;border-radius:3px;padding:1px 5px;font-size:10px;margin-right:4px">' + escapeHtml(item.ext || '?') + '</span>'
                + badge
                + (item.frame ? '<span style="background:#e0f2fe;color:#075985;border-radius:3px;padding:1px 5px;font-size:10px;margin-right:4px" title="来自 iframe 页面">🪟 iframe</span>' : '')
                + (q ? '<span style="background:#ede9fe;color:#6d28d9;border-radius:3px;padding:1px 5px;font-size:10px;margin-right:4px">📐 ' + q + 'p</span>' : '')
                + (g.variants.length > 1 ? '<span style="color:#6b7280;font-size:10px;margin-right:4px">+' + (g.variants.length - 1) + ' 个清晰度/CDN 变体</span>' : '')
                + (g.blobCount ? '<span style="color:#6b7280;font-size:10px;margin-right:4px">+' + g.blobCount + ' 个内容副本</span>' : '')
                + (item.url.length > 150 ? escapeHtml(item.url.slice(0, 150) + '…') : escapeHtml(item.url))
                + '</div>'
                + (isBlob ? '<div style="font-size:10px;color:#b45309">⚠️ 仅当前标签页有效；生成命令时自动回退到同源真实链接</div>' : '')
                + '<div style="display:flex;gap:6px;flex-wrap:wrap">'
                + '<button data-act="pick" style="border:1px solid #2563eb;background:#2563eb;color:#fff;border-radius:4px;cursor:pointer;padding:2px 10px;font:12px sans-serif">' + (sel ? '✓ 已选中' : '📌 选它生成') + '</button>'
                + '<button data-act="copy" style="border:1px solid #d1d5db;background:#f9fafb;border-radius:4px;cursor:pointer;padding:2px 8px;font:12px sans-serif">复制链接</button>'
                + '<button data-act="cmd" style="border:1px solid #d1d5db;background:#f9fafb;border-radius:4px;cursor:pointer;padding:2px 8px;font:12px sans-serif">复制命令</button>'
                + (g.variants.length > 1 ? '<button data-act="expand" style="border:1px solid #d1d5db;background:#f9fafb;border-radius:4px;cursor:pointer;padding:2px 8px;font:12px sans-serif">' + (state.expanded.has(g.key) ? '▲ 收起' : '▼ 变体 ' + g.variants.length) + '</button>' : '')
                + '</div>'
                + '<div data-role="variants" style="display:' + (state.expanded.has(g.key) ? 'block' : 'none') + ';margin-top:6px;padding-left:8px;border-left:2px solid #e5e7eb"></div>';

            row.querySelector('[data-act="pick"]').addEventListener('click', function () {
                state.selectedUrl = item.url;
                if (!state.fileName) state.fileName = safeName(document.title);
                state.segments = [];
                switchTab(1);
            });
            row.querySelector('[data-act="copy"]').addEventListener('click', function () {
                copyToClipboard(item.url).then(function (ok) { toast(ok ? '链接已复制' : '复制失败'); });
            });
            row.querySelector('[data-act="cmd"]').addEventListener('click', function () {
                state.selectedUrl = item.url;
                copyToClipboard(buildCommand()).then(function (ok) { toast(ok ? '命令已复制' : '复制失败'); });
            });
            const expandBtn = row.querySelector('[data-act="expand"]');
            if (expandBtn) expandBtn.addEventListener('click', function () {
                if (state.expanded.has(g.key)) state.expanded.delete(g.key);
                else state.expanded.add(g.key);
                render();
            });

            const box = row.querySelector('[data-role="variants"]');
            if (box && g.variants.length > 1) {
                g.variants.forEach(function (v) {
                    const vrow = document.createElement('div');
                    vrow.style.cssText = 'display:flex;align-items:center;gap:6px;padding:3px 0;font-size:11px;color:#6b7280';
                    let host = '';
                    try { host = new URL(v.url).host; } catch (e) { }
                    const vq = qualityOf(v.url);
                    const vsel = state.selectedUrl && state.selectedUrl.split('?')[0] === v.url.split('?')[0];
                    vrow.innerHTML = '<span style="min-width:44px;color:' + (vsel ? '#2563eb' : '#374151') + '">' + (vq ? vq + 'p' : '—') + '</span>'
                        + '<span style="flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">' + escapeHtml(host) + ' · ' + escapeHtml(v.source || '') + '</span>'
                        + '<button data-act="vsel" style="border:1px solid #d1d5db;background:#fff;border-radius:3px;cursor:pointer;padding:1px 6px;font:11px sans-serif">' + (vsel ? '✓ 已选中' : '选它') + '</button>';
                    vrow.querySelector('[data-act="vsel"]').addEventListener('click', function () {
                        state.selectedUrl = v.url;
                        if (!state.fileName) state.fileName = safeName(document.title);
                        state.segments = [];
                        switchTab(1);
                    });
                    box.appendChild(vrow);
                });
            }
            frag.appendChild(row);
        });

        content.appendChild(frag);
    }

    function renderTab1(content) {
        if (!state.selectedUrl) {
            content.innerHTML = '<div style="text-align:center;padding:30px;color:#6b7280">⚠️ 请先在"链接"tab 点一个「📌 选它生成」</div>';
            return;
        }
        const item = state.sniffed.find(x => x.url.split('?')[0] === state.selectedUrl.split('?')[0]);
        const ext = item ? item.ext : getExt(state.selectedUrl);
        const isHLS = ext === 'm3u8' || ext === 'm3u' || ext === 'mpd';

        // 选中信息 + 文件名
        let html = '<div style="background:#eff6ff;border:1px solid #bfdbfe;border-radius:4px;padding:8px;margin-bottom:10px">'
            + '📌 <b>' + escapeHtml(state.fileName || 'clip') + '</b> · ' + escapeHtml(ext)
            + '<div style="margin-top:4px;font-size:10px;color:#1e40af;word-break:break-all">' + escapeHtml(state.selectedUrl) + '</div>'
            + '</div>';

        // 文件名编辑
        html += '<div style="margin-bottom:10px">'
            + '<label style="display:block;margin-bottom:4px;color:#374151">📝 保存文件名</label>'
            + '<input id="__mc_fn" value="' + escapeHtml(state.fileName) + '" style="width:100%;padding:6px;border:1px solid #d1d5db;border-radius:4px;box-sizing:border-box;font:inherit">'
            + '</div>';

        // 时间段：m3u8 → --custom-range；直链 → --download-sections
        html += '<div style="margin-bottom:6px;color:#374151">'
            + '⏱ 时间段 <span style="color:#6b7280;font-size:10px">(6 位数字 HHMMSS；整行留空 = 下载整段；'
            + (isHLS ? 'm3u8 用 --custom-range' : '直链用 --download-sections，需 ffmpeg') + ')</span></div>'
            + '<div id="__mc_seglist"></div>'
            + '<button id="__mc_addseg" style="margin-top:6px;padding:6px 12px;background:#2563eb;color:#fff;border:none;border-radius:4px;cursor:pointer">➕ 添加时间段</button>';

        content.innerHTML = html;

        // 绑定事件
        content.querySelector('#__mc_fn').addEventListener('input', function (e) {
            state.fileName = safeName(e.target.value);
            e.target.value = state.fileName;
        });
        if (state.segments.length === 0) state.segments = [{ start: '', end: '' }];
        renderSegList(content.querySelector('#__mc_seglist'));
        content.querySelector('#__mc_addseg').addEventListener('click', function () {
            state.segments.push({ start: '', end: '' });
            renderSegList(content.querySelector('#__mc_seglist'));
        });
    }

    function renderSegList(box) {
        if (!box) return;
        box.innerHTML = '';
        state.segments.forEach(function (seg, i) {
            const row = document.createElement('div');
            row.style.cssText = 'display:flex;align-items:center;gap:6px;padding:4px 0';
            row.innerHTML = ''
                + '<span style="color:#6b7280;min-width:24px">#' + (i + 1) + '</span>'
                + '<input class="__mc_st" inputmode="numeric" maxlength="6" placeholder="起始" value="' + escapeHtml(seg.start) + '" style="width:80px;padding:4px;border:1px solid #d1d5db;border-radius:4px;font-family:monospace;box-sizing:border-box">'
                + '<span style="color:#9ca3af">—</span>'
                + '<input class="__mc_et" inputmode="numeric" maxlength="6" placeholder="结束" value="' + escapeHtml(seg.end) + '" style="width:80px;padding:4px;border:1px solid #d1d5db;border-radius:4px;font-family:monospace;box-sizing:border-box">'
                + '<button data-del="' + i + '" style="border:1px solid #ef4444;background:#fff;color:#ef4444;border-radius:4px;cursor:pointer;padding:1px 8px;font:inherit">✕</button>';
            const st = row.querySelector('.__mc_st');
            const et = row.querySelector('.__mc_et');
            st.addEventListener('input', function () {
                st.value = st.value.replace(/\D/g, '').slice(0, 6);
                state.segments[i].start = st.value;
            });
            et.addEventListener('input', function () {
                et.value = et.value.replace(/\D/g, '').slice(0, 6);
                state.segments[i].end = et.value;
            });
            row.querySelector('[data-del]').addEventListener('click', function () {
                state.segments.splice(i, 1);
                if (state.segments.length === 0) state.segments = [{ start: '', end: '' }];
                renderSegList(box);
            });
            box.appendChild(row);
        });
    }

    function renderTab2(content) {
        if (!state.selectedUrl) {
            content.innerHTML = '<div style="text-align:center;padding:30px;color:#6b7280">⚠️ 请先在"链接"tab 选一个</div>';
            return;
        }
        const cmd = buildCommand();
        const lineCount = cmd.split('\n').filter(function (l) {
            return l.startsWith(RE_BIN + ' ') || l.startsWith(YTDLP_BIN + ' ');
        }).length;

        content.innerHTML = ''
            + '<div style="margin-bottom:10px;font-size:11px;color:#6b7280">'
            + '📄 <b>文件名</b>: ' + escapeHtml(state.fileName || '(未命名)') + ' | '
            + '📋 <b>有效命令</b>: ' + lineCount + ' 条'
            + '<br>🌐 仅带域名的真实 URL 可用；blob 内容副本会自动回退或给出提示'
            + '</div>'
            + '<textarea id="__mc_cmd" spellcheck="false" style="width:100%;min-height:200px;max-height:300px;padding:8px;background:#0f172a;color:#94a3b8;border:1px solid #334155;border-radius:4px;font:11px monospace;box-sizing:border-box;resize:vertical;white-space:pre-wrap;word-break:break-all">' + escapeHtml(cmd) + '</textarea>'
            + '<div style="display:flex;gap:8px;margin-top:10px">'
            + '<button id="__mc_copy" style="flex:1;padding:8px;background:#2563eb;color:#fff;border:none;border-radius:4px;cursor:pointer;font-weight:600">📋 复制全部命令</button>'
            + '<button id="__mc_dl" style="flex:1;padding:8px;background:#10b981;color:#fff;border:none;border-radius:4px;cursor:pointer;font-weight:600">💾 下载 .txt</button>'
            + '</div>';

        content.querySelector('#__mc_copy').addEventListener('click', function () {
            const txt = content.querySelector('#__mc_cmd').value;
            copyToClipboard(txt).then(function (ok) { toast(ok ? '已复制！到终端粘贴即可' : '复制失败'); });
        });
        content.querySelector('#__mc_dl').addEventListener('click', function () {
            const txt = content.querySelector('#__mc_cmd').value;
            downloadTxt(txt, safeNameShort(state.fileName || 'clip') + '.txt');
        });
    }

    function render() {
        if (!badge) return;
        // 更新计数
        const countEl = document.getElementById('__mc_count');
        if (countEl) countEl.textContent = state.sniffed.length;
        const tab0 = document.getElementById('__mc_t0');
        const tab1 = document.getElementById('__mc_t1');
        if (tab0) tab0.textContent = state.sniffed.length;
        if (tab1) {
            const segs = state.segments && state.segments.some(function (s) { return s.start || s.end; });
            tab1.textContent = segs ? state.segments.length + '段' : '未设置';
        }
        // 如果 panel 显示着，重绘当前 tab
        if (panel && panel.style.display !== 'none' && panel.style.display !== '') {
            const content = panel.querySelector('#__mc_content');
            if (content) switchTab(currentTab);
        }
    }

    // ======================== 启动 ========================

    function run() {
        // 防重复
        if (run.__done) return;
        run.__done = true;

        // referer 初始
        try { state.referer = location.href; } catch (e) { }
        try { if (typeof document !== 'undefined') state.fileName = safeName(document.title); } catch (e) { }

        // 劫持
        hookFetch();
        hookXHR();
        hookJSONParse();
        hookTextDecoder();
        hookString();
        hookArray();
        hookBtoaAtob();
        // hookTypedArray 仅用于 key 嗅探，已停用（需要时在此重新注册）

        // 扫描
        startPerformanceScan();
        startDOMScan();
        hookHistory();
        hookPostMessage();

        // UI 与菜单只在顶层创建；子 frame 仅做「劫持 + 扫描 + 转发」，不插入面板
        if (IS_TOP) {
            if (document.body) buildUI();
            else {
                const ob = new MutationObserver(function () {
                    if (document.body) { buildUI(); ob.disconnect(); }
                });
                ob.observe(document.documentElement, { childList: true, subtree: true });
            }

            if (typeof GM_registerMenuCommand === 'function') {
                try {
                    GM_registerMenuCommand('🔗 显示/隐藏媒体嗅探面板', function () {
                        if (!badge) return;
                        if (!panel || !panel.isConnected) { buildUI(); return; }
                        panel.style.display = panel.style.display === 'none' ? 'block' : 'none';
                    });
                } catch (e) { }
                try {
                    GM_registerMenuCommand('📋 一键复制当前视频命令', function () {
                        if (state.sniffed.length === 0) { toast('还没抓到链接'); return; }
                        if (!state.selectedUrl) {
                            const gs = buildGroups().filter(function (g) { return !g.blobOnly; });
                            if (!gs.length) { toast('只有浏览器内链接，无法生成命令'); return; }
                            state.selectedUrl = gs[0].main.url; // 第一个视频的最高清晰度
                        }
                        copyToClipboard(buildCommand()).then(function (ok) { toast(ok ? '命令已复制' : '复制失败'); });
                    });
                } catch (e) { }
            }
        } else {
            // 心跳：顶层据此确认脚本确实注入了该 iframe（否则是宿主/沙箱层拦截）
            // 顶层监听器可能晚于 iframe 注册，重试几次避免丢失
            const hello = function () {
                try {
                    window.top.postMessage({ __mc: MSG_TAG, hello: true, frame: location.href }, '*');
                } catch (e) { }
            };
            hello();
            setTimeout(hello, 800);
            setTimeout(hello, 2500);
        }
    }

    // 立即启动（@run-at document-start）
    run();
})();