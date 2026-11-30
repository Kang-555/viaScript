// ==UserScript==
// @name         链接嗅探器
// @namespace    http://tampermonkey.net/
// @version      1.3
// @description  深度嗅探 m3u8/mp4 直链；跨 iframe 汇总 + Shadow DOM 面板 + 多时间段裁剪，一键复制 N_m3u8DL-RE / yt-dlp 命令
// @match        *://*/*
// @grant        GM_setClipboard
// @grant        GM_registerMenuCommand
// @grant        GM_webRequest
// @grant        GM_setValue
// @grant        GM_getValue
// @run-at       document-start
// ==/UserScript==

(function () {
    'use strict';

    const isIOS = /iPhone|iPad|iPod/i.test(navigator.userAgent);

    const _tag = 'm' + Math.random().toString(36).slice(2, 8);
    // 跨 frame 协议必须是固定常量：随机值会导致每个 realm 各自一份、互不匹配
    const MSG_TAG = '__link_sniffer_frame_v1';
    const IS_TOP = (function () { try { return window.self === window.top; } catch (e) { return true; } })();
    // allow-scripts：只补脚本权限（默认）；strip：整删（cat-catch 原版）；off：不处理
    const IFRAME_SANDBOX_MODE = 'allow-scripts';
    const CSS_CLASSES = {
        root: _tag + '-root',
        hidden: _tag + '-hid',
        tabHeader: _tag + '-th',
        tabBtn: _tag + '-tb',
        tabBtnActive: _tag + '-tb-a',
        closeBtn: _tag + '-cb',
        content: _tag + '-ct',
        btn: _tag + '-b',
        btnPrimary: _tag + '-b-p',
        btnRow: _tag + '-br',
        manualRow: _tag + '-mr',
        divider: _tag + '-dv',
        list: _tag + '-sl',
        item: _tag + '-si',
        itemSel: _tag + '-si-s',
        itemName: _tag + '-in',
        itemCheck: _tag + '-ic',
        itemCopy: _tag + '-ico',
        itemDl: _tag + '-id',
        empty: _tag + '-es',
        status: _tag + '-sb',
        picked: _tag + '-pr',
        secTitle: _tag + '-st',
        secTxt: _tag + '-stt',
        secHint: _tag + '-sth',
        timeRow: _tag + '-tr',
        timeInput: _tag + '-ti',
        timeSep: _tag + '-ts',
        fileRow: _tag + '-fr',
        fileInput: _tag + '-fi',
        cfgRow: _tag + '-cfr',
        cfgInput: _tag + '-cfi',
        warn: _tag + '-wn',
        summary: _tag + '-sm',
        sumLink: _tag + '-sln',
        sumLine: _tag + '-sml',
        prevTitle: _tag + '-pt',
        cmdBox: _tag + '-cx',
        toast: _tag + '-tt',
        restoreBtn: _tag + '-rb',
        restoreShow: _tag + '-rb-s',
    };

    // URL 后缀允许 ? # / 结尾；content-type 单独判定，不再混进 URL 正则
    const M3U8_URL_REGEX = /\.m3u8($|[?#/])/i;
    const MP4_URL_REGEX = /\.mp4($|[?#/])/i;
    const M3U8_CT_REGEX = /mpegurl/i;
    const MP4_CT_REGEX = /video\/mp4/i;

    const state = {
        sniffedUrls: [],       // [{ url, type, key, href }]
        selectedUrl: null,
        segments: [],
        fileName: '',
        currentTab: 0,
        referer: '',
        visitedRes: new Set(),
        customCommand: null,
        lastBuilt: '',
        listDirty: false,      // 列表条目 URL 被更新过，切回 Tab0 需重绘
        frames: new Set(),     // 已上报的 iframe 页面 URL
    };

    let _initialized = false;
    let _tryRunIntervalId = null;

    // ========== 类型识别 ==========

    function detectType(url, contentType) {
        if (MP4_URL_REGEX.test(url)) return 'mp4';
        if (M3U8_URL_REGEX.test(url)) return 'm3u8';
        if (contentType) {
            if (MP4_CT_REGEX.test(contentType)) return 'mp4';
            if (M3U8_CT_REGEX.test(contentType)) return 'm3u8';
        }
        return null;
    }

    function titleName() {
        return safeName(String(document.title || '').trim() || 'clip');
    }

    // ========== 嗅探 ==========

    function startSniffer() {
        const captureReferer = () => { state.referer = location.href; };
        captureReferer();

        // 1. XHR hook
        try {
            const origOpen = XMLHttpRequest.prototype.open;
            XMLHttpRequest.prototype.open = function (method, url, async) {
                this._url = url;
                this.addEventListener('load', () => {
                    try {
                        const u = this.responseURL || this._url;
                        const ct = this.getResponseHeader('content-type') || '';
                        const type = detectType(u, ct);
                        if (type) handleVideoFound(u, type);
                    } catch (e) { }
                });
                return origOpen.apply(this, arguments);
            };
        } catch (e) { }

        // 2. fetch hook
        const origFetch = window.fetch;
        if (origFetch) {
            window.fetch = async function (...args) {
                const url = args[0] instanceof Request ? args[0].url : String(args[0]);
                captureReferer();
                try {
                    const res = await origFetch.apply(this, args);
                    const ct = res.headers.get('content-type') || '';
                    const type = detectType(url, ct);
                    if (type) handleVideoFound(url, type);
                    return res;
                } catch (err) {
                    const type = detectType(url, '');
                    if (type) handleVideoFound(url, type);
                    throw err;
                }
            };
        }

        // 3. PerformanceObserver（一次性扫描 + list.getEntries 增量，比每次全量 getEntriesByType 高效）
        if (window.performance && typeof PerformanceObserver !== 'undefined') {
            try {
                performance.getEntriesByType('resource').forEach(entry => {
                    const type = detectType(entry.name, '');
                    if (type && !state.visitedRes.has(entry.name)) {
                        state.visitedRes.add(entry.name);
                        handleVideoFound(entry.name, type);
                    }
                });
                const ob = new PerformanceObserver(list => {
                    list.getEntries().forEach(entry => {
                        if (state.visitedRes.has(entry.name)) return;
                        state.visitedRes.add(entry.name);
                        const type = detectType(entry.name, '');
                        if (type) handleVideoFound(entry.name, type);
                    });
                });
                ob.observe({ entryTypes: ['resource'] });
            } catch (e) { }
        }

        // 4. DOM 遍历 + MutationObserver（加 debounce 避免 SPA 高频变动卡顿）
        //    递归扫描同源 iframe 内的 video/source（跨域 iframe 的 contentDocument 为 null 自动跳过）
        const scanMediaInDoc = (doc, scannedDocs) => {
            if (!doc || !doc.querySelectorAll || scannedDocs.has(doc)) return;
            scannedDocs.add(doc);
            doc.querySelectorAll('video, source').forEach(el => {
                let src = el.getAttribute('src') || el.currentSrc || '';
                if (!src || src.startsWith('blob:')) return;
                let type = detectType(src, '');
                if (type) handleVideoFound(src, type);
                if (src && !/^https?:/.test(src) && src.startsWith('/')) {
                    src = location.origin + src;
                    type = detectType(src, '');
                    if (type) handleVideoFound(src, type);
                }
            });
            try {
                doc.querySelectorAll('iframe').forEach(iframe => {
                    let idoc = null;
                    try { idoc = iframe.contentDocument; } catch (e) { }
                    if (idoc) scanMediaInDoc(idoc, scannedDocs);
                });
            } catch (e) { }
        };
        const scanDOMNow = () => scanMediaInDoc(document, new Set());
        let scanTimer = null;
        const scanDOM = () => {
            if (scanTimer) clearTimeout(scanTimer);
            scanTimer = setTimeout(scanDOMNow, 250);
        };
        scanDOMNow();
        if (document.body) {
            const mo = new MutationObserver(() => scanDOM());
            mo.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
        }

        // 5. GM_webRequest：自重定向只为拿到 details.url（TM 标准做法）
        //    回调加 URL 校验 + try/catch，避免宿主传入异常对象时影响其它钩子
        try {
            if (typeof GM_webRequest === 'function') {
                GM_webRequest([
                    { selector: '*://*/*.m3u8*', action: { redirect: { from: '(.*)', to: '$1' } } },
                    { selector: '*://*/*.mp4*', action: { redirect: { from: '(.*)', to: '$1' } } },
                ], function (info, message, details) {
                    try {
                        const u = details && details.url;
                        if (typeof u !== 'string' || !/^https?:/i.test(u)) return;
                        const t = detectType(u, '');
                        if (t) handleVideoFound(u, t, location.href);
                    } catch (e) { }
                });
            }
        } catch (e) { }

        // 6. history pushState/replaceState hook（原两个 wrapHistory 调用重复，合并成 forEach 一次）
        try {
            ['pushState', 'replaceState'].forEach(type => {
                const orig = history[type];
                history[type] = function () {
                    const rv = orig.apply(this, arguments);
                    captureReferer();
                    scanDOMNow();
                    window.dispatchEvent(new Event(type));
                    return rv;
                };
            });
        } catch (e) { }

        // 7. postMessage 统一在 hookPostMessage() 注册（run 里调用，所有 frame 都监听）
    }

    /**
     * 跨 frame 协议：
     *   子 frame  addMedia → { __mc: MSG_TAG, report: true, url, referer, frame } → top
     *   顶层      收到 report 后写入自己的 state（统一去重 + 统一 UI）
     *   站内      纯字符串 / 普通 object 里的 URL 仍按普通嗅探处理
     */
    function hookPostMessage() {
        window.addEventListener('message', function (ev) {
            const d = ev.data;
            if (!d) return;
            if (typeof d === 'string') {
                const t = detectType(d, '');
                if (t) handleVideoFound(d, t, location.href);
                return;
            }
            if (typeof d !== 'object') return;
            if (d.__mc === undefined) {
                // 普通 object：站内通信里夹带的 URL
                if (typeof d.url === 'string') {
                    const t = detectType(d.url, '');
                    if (t) handleVideoFound(d.url, t, location.href);
                }
                return;
            }
            if (d.__mc !== MSG_TAG) return;   // 其它脚本的协议消息，忽略而非当 URL 处理
            if (IS_TOP) {
                if (ev.source === window || !d.report) return;
                if (d.frame) state.frames.add(String(d.frame));
                if (typeof d.url !== 'string' || !/^https?:/i.test(d.url)) return;
                const t = detectType(d.url, '');
                if (t) handleVideoFound(d.url, t, d.referer || d.frame || '');
            } else if (d.reset) {
                state.visitedRes.clear();
            }
        }, true);
    }

    /**
     * 处理 iframe：删除 sandbox 属性
     * 否则沙箱 iframe 内无法注入嗅探脚本，也拿不到 contentDocument（对应 cat-catch issues #576 方案）
     */
    function setupIframeProcessing() {
        if (!IS_TOP || IFRAME_SANDBOX_MODE === 'off') return;
        const processIframe = (iframe) => {
            if (!iframe || !iframe.hasAttribute || !iframe.hasAttribute('sandbox')) return;
            if (iframe.__mcFramePatched) return;
            const sb = String(iframe.getAttribute('sandbox') || '');
            if (/\ballow-scripts\b/i.test(sb)) return;
            try {
                const clonedIframe = iframe.cloneNode(true);
                if (IFRAME_SANDBOX_MODE === 'strip') clonedIframe.removeAttribute('sandbox');
                else clonedIframe.setAttribute('sandbox', (sb + ' allow-scripts').trim());
                clonedIframe.__mcFramePatched = true;
                if (iframe.parentNode) iframe.parentNode.replaceChild(clonedIframe, iframe);
            } catch (e) { }
        };

        const scan = () => {
            try { document.querySelectorAll('iframe').forEach(processIframe); } catch (e) { }
        };

        if (document.body) scan();
        else document.addEventListener('DOMContentLoaded', scan, { once: true });

        try {
            const observer = new MutationObserver((mutationsList) => {
                for (const mutation of mutationsList) {
                    if (mutation.type === 'attributes') {
                        if (mutation.target && mutation.target.nodeName === 'IFRAME') {
                            mutation.target.__mcFramePatched = false;
                            processIframe(mutation.target);
                        }
                        continue;
                    }
                    if (mutation.type !== 'childList') continue;
                    mutation.addedNodes.forEach(node => {
                        if (!node || node.nodeType !== 1) return;
                        if (node.nodeName === 'IFRAME') processIframe(node);
                        else if (node.querySelectorAll) {
                            try { node.querySelectorAll('iframe').forEach(processIframe); } catch (e) { }
                        }
                    });
                }
            });
            observer.observe(document.body || document.documentElement, {
                childList: true, subtree: true, attributes: true, attributeFilter: ['sandbox']
            });
        } catch (e) { }
    }

    // ========== 嗅探到视频统一入口 ==========

    function handleVideoFound(url, type, href) {
        if (typeof url !== 'string' || !/^https?:/i.test(url)) return;
        if (type !== 'mp4' && type !== 'm3u8') type = detectType(url, '');
        if (!type) return;
        const ref = href || state.referer || location.href;

        // 子 frame 只转发，不维护自己的链接池（iframe 里没有 UI，存了也看不见）
        if (!IS_TOP) {
            try {
                window.top.postMessage({
                    __mc: MSG_TAG, report: true,
                    url: url, referer: ref, frame: location.href
                }, '*');
            } catch (e) { }
            return;
        }

        // 同一视频换了 auth_key/token：复用条目但更新为最新 URL，避免复制过期签名
        const norm = type + '::' + url.split('?')[0];
        const hit = state.sniffedUrls.find(x => x.key === norm);
        if (hit) {
            if (hit.url === url) return;
            const old = hit.url;
            hit.url = url;
            hit.href = ref;
            if (state.selectedUrl === old) state.selectedUrl = url;
            state.listDirty = true;
            if (state.currentTab === 0) renderTab1(true);
            else renderStatus();
            return;
        }

        state.sniffedUrls.push({ url: url, type: type, key: norm, href: ref });
        appendSniffedItem();
        renderStatus();
    }

    // ========== 命令生成 ==========

    const UA_ANDROID = 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36';

    const DEFAULT_DL_PATH = '~/test/N_m3u8DL-RE';
    const DL_PATH_KEY = 'n_m3u8dl_path';

    function getDlPath() {
        try {
            let v = typeof GM_getValue === 'function' ? GM_getValue(DL_PATH_KEY, '') : '';
            if (!v) {
                try { v = localStorage.getItem(DL_PATH_KEY) || ''; } catch (e) { }
            }
            return String(v || '').trim() || DEFAULT_DL_PATH;
        } catch (e) {
            return DEFAULT_DL_PATH;
        }
    }

    function setDlPath(val) {
        const v = String(val || '').trim() || DEFAULT_DL_PATH;
        try {
            if (typeof GM_setValue === 'function') GM_setValue(DL_PATH_KEY, v);
            else localStorage.setItem(DL_PATH_KEY, v);
        } catch (e) { }
        return v;
    }

    const DEFAULT_YTDLP_PATH = '~/yt-dlp';
    const YTDLP_PATH_KEY = 'yt_dlp_path';

    function getYtDlpPath() {
        try {
            let v = typeof GM_getValue === 'function' ? GM_getValue(YTDLP_PATH_KEY, '') : '';
            if (!v) {
                try { v = localStorage.getItem(YTDLP_PATH_KEY) || ''; } catch (e) { }
            }
            return String(v || '').trim() || DEFAULT_YTDLP_PATH;
        } catch (e) {
            return DEFAULT_YTDLP_PATH;
        }
    }

    function setYtDlpPath(val) {
        const v = String(val || '').trim() || DEFAULT_YTDLP_PATH;
        try {
            if (typeof GM_setValue === 'function') GM_setValue(YTDLP_PATH_KEY, v);
            else localStorage.setItem(YTDLP_PATH_KEY, v);
        } catch (e) { }
        return v;
    }

    function safeName(s) {
        return String(s || 'clip').replace(/\s+/g, '').replace(/[\\/:*?"<>|]/g, '_');
    }

    function escapeHtml(s) {
        return String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
    }

    function toHMS(str) {
        str = String(str || '').replace(/\D/g, '').padStart(6, '0');
        if (str.length !== 6) return null;
        return str.substring(0, 2) + ':' + str.substring(2, 4) + ':' + str.substring(4, 6);
    }

    /** 输入 6 位纯数字 HHMMSS，加/减分钟数，返回 6 位纯数字字符串；溢出或非法返回空 */
    function addMinutes(time6, deltaMin) {
        const t = String(time6 || '').replace(/\D/g, '');
        if (t.length !== 6) return '';
        const h = parseInt(t.slice(0, 2), 10);
        const m = parseInt(t.slice(2, 4), 10);
        const s = parseInt(t.slice(4, 6), 10);
        let total = h * 3600 + m * 60 + s + deltaMin * 60;
        if (total < 0) return '';
        const maxSec = 24 * 3600 - 1;   // 不跨天
        if (total > maxSec) total = maxSec;
        const hh = Math.floor(total / 3600);
        const mm = Math.floor((total % 3600) / 60);
        const ss = total % 60;
        return String(hh).padStart(2, '0') + String(mm).padStart(2, '0') + String(ss).padStart(2, '0');
    }

    function buildCommand() {
        if (!state.selectedUrl) return '';
        const item = state.sniffedUrls.find(x => x.url === state.selectedUrl)
            || state.sniffedUrls.find(x => x.url.split('?')[0] === state.selectedUrl.split('?')[0]);
        const type = item ? item.type : (detectType(state.selectedUrl, '') || 'm3u8');
        // Referer 按条目存：来自 iframe 的链接必须带 iframe 页面 URL，否则 403
        const ref = (item && item.href) || state.referer || location.href;
        const baseName = safeName(state.fileName || titleName());

        // MP4：yt-dlp 按时间段下载，每段一条命令
        if (type === 'mp4') {
            const lines = ['mkdir -p ~/storage/downloads/' + baseName];
            const segs = state.segments.slice();
            if (segs.length === 0) segs.push({ start: '', end: '' });
            segs.forEach(function (seg, i) {
                const outName = String(i + 1).padStart(2, '0');
                const parts = [
                    getYtDlpPath() + ' "' + state.selectedUrl + '"',
                    '--add-headers "User-Agent: ' + UA_ANDROID + '"',
                    '--add-headers "Referer: ' + ref + '"',
                    '--no-playlist',
                    '--merge-output-format mp4',
                    '--remux-video mp4',
                    '--force-keyframes-at-cuts',
                    '-S vcodec:h264,lang,quality,res,fps,hdr:12,acodec:aac',
                ];
                const s = toHMS(seg.start);
                const e = toHMS(seg.end);
                if (seg.start && seg.end && s && e) parts.push('--download-sections "*' + s + '-' + e + '"');
                parts.push('-o ~/storage/downloads/' + baseName + '/' + outName + '.mp4');
                lines.push('# ===== 第' + (i + 1) + '段 =====');
                lines.push(parts.join(' '));
                lines.push('');
            });
            return lines.join('\n');
        }

        // M3U8/MPD：按时间段拆分，每段一条命令
        const lines = ['mkdir -p ~/storage/downloads/' + baseName];
        const segs = state.segments.slice();
        if (segs.length === 0) segs.push({ start: '', end: '' });
        segs.forEach(function (seg, i) {
            const base = [
                getDlPath() + ' "' + state.selectedUrl + '"',
                '-H "User-Agent: ' + UA_ANDROID + '"',
                '-H "Referer: ' + ref + '"',
                '--thread-count 8', '--download-retry-count 5',
                '--log-level WARN', '--auto-select',
                '--binary-merge', '--check-segments-count false',
                '--tmp-dir ~/storage/downloads/' + baseName + '/.tmp',
                '--save-dir ~/storage/downloads/' + baseName,
            ];
            const s = toHMS(seg.start);
            const e = toHMS(seg.end);
            if (seg.start && seg.end && s && e) base.push('--custom-range "' + s + '-' + e + '"');
            base.push('--save-name "' + String(i + 1).padStart(2, '0') + '"');
            lines.push('# ===== 第' + (i + 1) + '段 =====');
            lines.push(base.join(' '));
            lines.push('');
        });
        return lines.join('\n');
    }

    // ========== 剪贴板 / 下载 ==========

    function copyToClipboard(text) {
        return new Promise((resolve) => {
            if (navigator.clipboard && navigator.clipboard.writeText && window.isSecureContext) {
                navigator.clipboard.writeText(text).then(() => resolve(true), () => fallbackCopy(text, resolve));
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
        ta.style.position = 'fixed';
        ta.style.left = '-9999px';
        ta.style.top = '-9999px';
        ta.style.opacity = '0';
        document.body.appendChild(ta);
        ta.select();
        try { document.execCommand('copy'); resolve(true); }
        catch (e) { resolve(false); }
        ta.remove();
    }

    function downloadTxt(content, filename) {
        if (isIOS) {
            const url = 'data:text/plain;charset=utf-8,' + encodeURIComponent(content);
            const w = window.open(url, '_blank');
            if (!w) location.href = url;
            showToast('iOS: 长按文本 → 存储到文件');
            return;
        }
        try {
            const blob = new Blob([content], { type: 'text/plain' });
            const a = document.createElement('a');
            a.href = URL.createObjectURL(blob);
            a.download = filename;
            a.style.display = 'none';
            document.body.appendChild(a);
            a.click();
            a.remove();
            setTimeout(() => URL.revokeObjectURL(a.href), 1000);
        } catch (e) {
            copyToClipboard(content).then(() => showToast('下载失败，已复制到剪贴板'));
        }
    }

    // ========== UI / Shadow DOM ==========

    const C = CSS_CLASSES;
    const CSS = `
    .${C.root}{position:fixed;bottom:calc(3px + env(safe-area-inset-bottom));left:10px;z-index:999999;width:min(340px,calc(100vw - 20px));max-height:40vh;height:auto;border-radius:6px;border:1px solid #4caf50;background:rgba(0,0,0,0.85);color:#fff;font-size:11px;font-family:sans-serif;display:flex;flex-direction:column;overflow:hidden;-webkit-backdrop-filter:blur(4px);backdrop-filter:blur(4px);transition:bottom .15s ease;align-self:flex-start;}
    .${C.root}.${C.hidden}{display:none;}
    .${C.tabHeader}{display:flex;background:rgba(255,255,255,0.06);border-bottom:1px solid rgba(255,255,255,0.1);flex-shrink:0;}
    .${C.tabBtn}{flex:1;padding:7px 4px;background:transparent;color:#aaa;border:none;border-bottom:2px solid transparent;cursor:pointer;font-size:11px;transition:all .15s;-webkit-tap-highlight-color:transparent;}
    .${C.tabBtn}.${C.tabBtnActive}{color:#4caf50;border-bottom:2px solid #4caf50;}
    .${C.closeBtn}{padding:4px 10px;color:#888;font-size:14px;background:transparent;border:none;border-left:1px solid rgba(255,255,255,0.1);cursor:pointer;-webkit-tap-highlight-color:transparent;}
    .${C.content}{flex:1;overflow-y:auto;padding:6px 0;-webkit-overflow-scrolling:touch;}
    .${C.btn}{background:transparent;border:1px solid #4caf50;color:#4caf50;padding:7px 10px;border-radius:3px;cursor:pointer;font-size:11px;-webkit-tap-highlight-color:transparent;touch-action:manipulation;}
    .${C.btn}.${C.btnPrimary}{background:#4caf50;color:#000;}
    .${C.btn}.${C.btnPrimary}:active{background:#6dcf72;}
    .${C.btnRow}{display:flex;gap:8px;padding:0 8px;margin-top:8px;}
    .${C.btnRow} .${C.btn}{flex:1;}
    .${C.manualRow}{padding:0 8px 6px;}
    .${C.divider}{height:1px;background:rgba(255,255,255,0.06);margin:4px 0;}
    .${C.list}{list-style:none;margin:0;padding:0;}
    .${C.item}{padding:8px 8px;border-bottom:1px solid rgba(255,255,255,0.06);cursor:pointer;display:flex;align-items:center;gap:6px;-webkit-tap-highlight-color:rgba(76,175,80,0.2);}
    .${C.item}.${C.itemSel}{background:rgba(76,175,80,0.15);border-left:3px solid #4caf50;padding-left:5px;}
    .${C.itemName}{font-weight:bold;flex:1;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;font-size:11px;}
    .${C.itemCheck}{color:#4caf50;font-size:12px;flex-shrink:0;}
    .${C.itemCopy}{background:rgba(76,175,80,0.25);border:1px solid #4caf50;color:#4caf50;font-size:10px;padding:2px 6px;border-radius:3px;cursor:pointer;flex-shrink:0;-webkit-tap-highlight-color:transparent;touch-action:manipulation;line-height:1.2;}
    .${C.itemCopy}:active{background:rgba(76,175,80,0.5);color:#000;}
    .${C.itemDl}{background:rgba(76,175,80,0.35);border:1px solid #4caf50;color:#4caf50;font-size:11px;padding:2px 5px;border-radius:3px;cursor:pointer;flex-shrink:0;-webkit-tap-highlight-color:transparent;touch-action:manipulation;line-height:1.2;}
    .${C.itemDl}:active{background:rgba(76,175,80,0.6);color:#000;}
    .${C.empty}{text-align:center;padding:16px;color:#666;}
    .${C.status}{padding:4px 8px;border-top:1px solid rgba(255,255,255,0.06);color:#aaa;font-size:10px;flex-shrink:0;}
    .${C.picked}{padding:8px;background:rgba(76,175,80,0.1);border-bottom:1px solid rgba(255,255,255,0.06);cursor:pointer;color:#4caf50;font-weight:bold;font-size:11px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}
    .${C.secTitle}{padding:6px 8px;color:#888;font-size:10px;border-bottom:1px solid rgba(255,255,255,0.06);margin-top:4px;display:flex;align-items:center;justify-content:space-between;}
    .${C.secTitle} .${C.secTxt}{color:#888;}
    .${C.secTitle} .${C.secHint}{color:#555;font-size:9px;font-weight:normal;}
    .${C.timeRow}{display:flex;align-items:center;justify-content:center;gap:8px;padding:4px 8px 8px;}
    .${C.timeInput}{width:70px;font-family:monospace;font-size:14px;text-align:center;color:#fff;border:1px solid rgba(255,255,255,0.25);border-radius:3px;padding:4px 4px;outline:none;flex-shrink:0;background:rgba(255,255,255,0.06);}
    .${C.timeInput}:focus{border-color:#4caf50;}
    .${C.timeSep}{color:#888;flex-shrink:0;}
    .${C.fileRow}{padding:4px 8px 8px;}
    .${C.fileInput}{width:100%;padding:6px;background:#0f3460;color:#fff;border:1px solid rgba(255,255,255,0.15);border-radius:3px;font-size:12px;outline:none;box-sizing:border-box;resize:none;min-height:30px;max-height:80px;overflow-y:auto;line-height:1.4;white-space:pre-wrap;word-break:break-all;}
    .${C.fileInput}:focus{border-color:#4caf50;}
    .${C.cfgRow}{padding:4px 8px 8px;}
    .${C.cfgInput}{width:100%;box-sizing:border-box;padding:6px;background:#0f3460;color:#fff;border:1px solid rgba(255,255,255,0.15);border-radius:3px;font-size:11px;font-family:monospace;outline:none;}
    .${C.cfgInput}:focus{border-color:#4caf50;}
    .${C.warn}{text-align:center;padding:16px;color:#ff9800;font-size:11px;}
    .${C.summary}{padding:6px 8px;font-size:11px;border-bottom:1px solid rgba(255,255,255,0.06);line-height:1.7;}
    .${C.summary} .${C.sumLink}{color:#4caf50;font-weight:bold;}
    .${C.summary} .${C.sumLine}{color:#aaa;}
    .${C.prevTitle}{padding:6px 8px;color:#888;font-size:10px;}
    .${C.cmdBox}{margin:0 8px;background:#0a0a1a;color:#6f9;border:1px solid #333;font-family:monospace;font-size:11px;padding:8px;border-radius:3px;min-height:80px;width:calc(100% - 16px);box-sizing:border-box;outline:none;line-height:1.5;white-space:pre-wrap;word-break:break-all;}
    .${C.toast}{position:fixed;bottom:60px;left:50%;transform:translateX(-50%);background:#4caf50;color:#000;padding:8px 16px;border-radius:4px;font-size:12px;z-index:1000000;box-shadow:0 2px 8px rgba(0,0,0,0.5);pointer-events:none;opacity:0;transition:opacity .2s;max-width:80vw;text-align:center;}
    .${C.toast}.show{opacity:1;}
    .${C.restoreBtn}{position:fixed;bottom:80px;right:10px;width:32px;height:32px;border-radius:50%;background:rgba(76,175,80,0.85);color:#000;font-size:16px;border:none;cursor:pointer;z-index:999998;box-shadow:0 2px 8px rgba(0,0,0,0.5);display:none;-webkit-tap-highlight-color:transparent;}
    .${C.restoreBtn}.${C.restoreShow}{display:flex;align-items:center;justify-content:center;}
    `;

    let shadowRoot, rootEl, contentEl, statusEl;
    let restoreBtnEl;
    let _hostId = _tag + '-h';

    function initPanel() {
        if (shadowRoot) return;
        if (document.getElementById(_hostId)) return;

        const host = document.createElement('div');
        host.id = _hostId;
        host.style.cssText = 'all:initial;position:fixed;top:0;left:0;width:0;height:0;z-index:2147483647;display:block !important;';
        try {
            document.body.appendChild(host);
        } catch (e) {
            try { document.documentElement.appendChild(host); } catch (ee) { return; }
        }
        shadowRoot = host.attachShadow({ mode: 'open' });

        const style = document.createElement('style');
        style.textContent = CSS;
        shadowRoot.appendChild(style);

        rootEl = document.createElement('div');
        rootEl.className = C.root;
        rootEl.innerHTML = `
            <div class="${C.tabHeader}">
                <button class="${C.tabBtn} ${C.tabBtnActive}" data-tab="0">嗅探</button>
                <button class="${C.tabBtn}" data-tab="1">时间段</button>
                <button class="${C.tabBtn}" data-tab="2">生成</button>
                <button class="${C.closeBtn}" title="关闭">×</button>
            </div>
            <div class="${C.content}"></div>
            <div class="${C.status}">共 0 个 | 嗅探中...</div>
        `;
        shadowRoot.appendChild(rootEl);

        restoreBtnEl = document.createElement('button');
        restoreBtnEl.className = C.restoreBtn;
        restoreBtnEl.textContent = '⬇';
        restoreBtnEl.title = '恢复面板';
        restoreBtnEl.addEventListener('click', () => {
            rootEl.classList.remove(C.hidden);
            restoreBtnEl.classList.remove(C.restoreShow);
            if (state.currentTab === 2) {
                const tb = rootEl.querySelector('.' + C.cmdBox);
                if (tb) tb.value = buildCommand();
            }
        });
        shadowRoot.appendChild(restoreBtnEl);

        contentEl = rootEl.querySelector('.' + C.content);
        statusEl = rootEl.querySelector('.' + C.status);

        rootEl.querySelectorAll('.' + C.tabBtn).forEach(btn => {
            btn.addEventListener('click', () => switchTab(parseInt(btn.dataset.tab)));
        });
        rootEl.querySelector('.' + C.closeBtn).addEventListener('click', () => {
            rootEl.classList.add(C.hidden);
            restoreBtnEl.classList.add(C.restoreShow);
        });

        renderTab();
        renderStatus();
        setupViewportAdjust();

        if (typeof GM_registerMenuCommand === 'function') {
            try {
                GM_registerMenuCommand('显示/隐藏视频嗅探面板', () => {
                    rootEl.classList.toggle(C.hidden);
                    restoreBtnEl.classList.toggle(C.restoreShow);
                });
                GM_registerMenuCommand('设置 N_m3u8DL-RE 命令行路径', () => {
                    const v = prompt('N_m3u8DL-RE 可执行文件路径：', getDlPath());
                    if (v !== null) {
                        setDlPath(v);
                        showToast('已保存: ' + getDlPath());
                        if (state.currentTab === 2) renderTab3();
                    }
                });
            } catch (e) { }
        }
    }

    function setupViewportAdjust() {
        if (window.visualViewport) {
            const update = () => {
                const offset = window.innerHeight - window.visualViewport.height;
                if (rootEl) rootEl.style.bottom = `calc(3px + env(safe-area-inset-bottom) + ${Math.max(0, offset)}px)`;
            };
            window.visualViewport.addEventListener('resize', update);
            window.visualViewport.addEventListener('scroll', update);
        }
    }

    function showToast(msg) {
        let toast = shadowRoot.querySelector('.' + C.toast);
        if (!toast) {
            toast = document.createElement('div');
            toast.className = C.toast;
            shadowRoot.appendChild(toast);
        }
        toast.textContent = msg;
        toast.classList.add('show');
        clearTimeout(toast._t);
        toast._t = setTimeout(() => toast.classList.remove('show'), 1800);
    }

    function switchTab(idx) {
        state.currentTab = idx;
        rootEl.querySelectorAll('.' + C.tabBtn).forEach((b, i) => b.classList.toggle(C.tabBtnActive, i === idx));
        renderTab();
    }

    function renderTab() {
        if (state.currentTab === 0) renderTab1();
        else if (state.currentTab === 1) renderTab2();
        else renderTab3();
    }

    function renderStatus() {
        if (!statusEl) return;
        statusEl.textContent = `共 ${state.sniffedUrls.length} 个 | 嗅探中...`
            + (state.frames.size ? ` | 🪟 ${state.frames.size} 个 iframe` : '');
    }

    function renderTab1(force) {
        const items = state.sniffedUrls;
        let ul = contentEl.querySelector('.' + C.list);
        // 条目数变化 / URL 被更新 / 强制 → 全量重建，避免切回 Tab0 时列表停在旧数据
        if (force || state.listDirty || (ul && ul.children.length !== items.length)) {
            contentEl.innerHTML = '';
            ul = null;
            state.listDirty = false;
        }
        if (!ul) {
            let html = `
                <div class="${C.manualRow}">
                    <button class="${C.btn}" id="manual-paste">手动粘贴</button>
                </div>
                <div class="${C.divider}"></div>
            `;
            if (items.length === 0) html += `<div class="${C.empty}">等待嗅探视频资源 (m3u8/mp4)...</div>`;
            else html += `<ul class="${C.list}"></ul>`;
            contentEl.innerHTML = html;
            if (items.length > 0) {
                ul = contentEl.querySelector('.' + C.list);
                items.forEach((item, i) => ul.appendChild(createSnifferItem(item, i)));
            }
            bindTab1Events();
        } else {
            updateAllSelectedClasses();
        }
    }

    function triggerDownload(url, filename) {
        showToast('触发下载...');
        const a = document.createElement('a');
        a.href = url;
        a.download = filename;
        a.rel = 'noopener';
        if (isIOS) a.target = '_blank';
        a.style.display = 'none';
        document.body.appendChild(a);
        a.click();
        a.remove();
    }

    function createSnifferItem(item, idx) {
        const url = item.url;
        const type = item.type;
        const rawName = (url.split('/').pop().split('?')[0]) || 'clip';
        const name = escapeHtml(rawName.replace(/\s+/g, ''));
        const isSel = state.selectedUrl && state.selectedUrl.split('?')[0] === url.split('?')[0];
        const li = document.createElement('li');
        li.className = C.item + (isSel ? ' ' + C.itemSel : '');
        li.dataset.idx = idx;
        li.dataset.url = url;
        li.title = url;
        const typeLabel = type === 'mp4' ? '🎬' : '📺';
        li.innerHTML = `
            <span class="${C.itemName}">${typeLabel} ${name}</span>
            ${isSel ? '<span class="' + C.itemCheck + '">✓</span>' : ''}
            <button class="${C.itemDl}" title="直接下载">⬇</button>
            <button class="${C.itemCopy}" title="复制链接">复制</button>
        `;
        li.querySelector('.' + C.itemCopy).addEventListener('click', (e) => {
            e.stopPropagation();
            copyToClipboard(url).then(ok => showToast(ok ? '链接已复制' : '复制失败'));
        });
        li.querySelector('.' + C.itemDl).addEventListener('click', (e) => {
            e.stopPropagation();
            triggerDownload(url, safeName(rawName));
        });
        li.addEventListener('click', () => {
            state.selectedUrl = url;
            state.segments = [];
            switchTab(1);
        });
        return li;
    }

    function appendSniffedItem() {
        renderStatus();
        if (!contentEl || state.currentTab !== 0) return;
        const ul = contentEl.querySelector('.' + C.list);
        // 列表落后不止一条（例如刚从别的 tab 切回来）→ 全量重建
        if (!ul || ul.children.length !== state.sniffedUrls.length - 1) { renderTab1(true); return; }
        const empty = contentEl.querySelector('.' + C.empty);
        if (empty) empty.remove();
        const last = state.sniffedUrls[state.sniffedUrls.length - 1];
        ul.appendChild(createSnifferItem(last, state.sniffedUrls.length - 1));
    }

    function updateAllSelectedClasses() {
        const ul = contentEl.querySelector('.' + C.list);
        if (!ul) return;
        ul.querySelectorAll('.' + C.item).forEach(li => {
            const url = li.dataset.url;
            const isSel = state.selectedUrl && state.selectedUrl.split('?')[0] === url.split('?')[0];
            li.classList.toggle(C.itemSel, isSel);
            const check = li.querySelector('.' + C.itemCheck);
            if (isSel) {
                if (!check) {
                    const s = document.createElement('span');
                    s.className = C.itemCheck;
                    s.textContent = '✓';
                    li.appendChild(s);
                }
            } else { if (check) check.remove(); }
        });
    }

    function bindTab1Events() {
        contentEl.querySelector('#manual-paste')?.addEventListener('click', () => {
            const url = prompt('粘贴视频链接 (m3u8/mp4)：');
            if (url && url.trim()) {
                const type = detectType(url.trim(), '');
                if (type) {
                    handleVideoFound(url.trim(), type);
                    state.selectedUrl = url.trim();
                    state.segments = [];
                    switchTab(1);
                } else { showToast('无法识别的链接格式'); }
            }
        });
    }

    function getSelectedType() {
        if (!state.selectedUrl) return null;
        const item = state.sniffedUrls.find(x => x.url === state.selectedUrl);
        return item ? item.type : detectType(state.selectedUrl, '');
    }

    function renderTab2() {
        if (!state.selectedUrl) {
            contentEl.innerHTML = `<div class="${C.warn}">⚠️ 请先在嗅探 tab 选择一个视频</div>`;
            return;
        }
        const type = getSelectedType();
        const typeLabel = type === 'mp4' ? 'MP4' : 'M3U8';
        const urlName = escapeHtml((state.selectedUrl.split('/').pop().split('?')[0] || state.selectedUrl).replace(/\s+/g, ''));
        if (state.segments.length === 0) state.segments = [{ start: '', end: '' }];

        const timeBlock = `
                <div class="${C.secTitle}"><span class="${C.secTxt}">── 时间段列表 ──</span><span class="${C.secHint}">HHMMSS 6位·整行留空=整段</span></div>
                <div id="seg-list"></div>
                <div class="${C.timeRow}">
                    <button class="${C.btn}" id="add-seg" type="button">➕ 添加时间段</button>
                </div>
            `;

        contentEl.innerHTML = `
            <div class="${C.picked}">📌 [${typeLabel}] ${urlName}</div>
            ${timeBlock}
            <div class="${C.secTitle}"><span class="${C.secTxt}">── 文件名 ──</span></div>
            <div class="${C.fileRow}">
                <textarea class="${C.fileInput}" id="file-name" rows="2" placeholder="保存文件名">${escapeHtml(state.fileName || titleName())}</textarea>
            </div>
        `;

        renderSegmentList();

        const fn = contentEl.querySelector('#file-name');
        fn.addEventListener('input', () => {
            state.fileName = fn.value;
            fn.style.height = '0px';
            fn.style.height = Math.min(fn.scrollHeight, 80) + 'px';
        });
        fn.style.height = '0px';
        fn.style.height = Math.min(fn.scrollHeight, 80) + 'px';

        const addBtn = contentEl.querySelector('#add-seg');
        if (addBtn) addBtn.addEventListener('click', () => {
            state.segments.push({ start: '', end: '' });
            renderSegmentList();
        });

        contentEl.querySelector('.' + C.picked).addEventListener('click', () => switchTab(0));
    }

    function renderSegmentList() {
        const box = contentEl.querySelector('#seg-list');
        if (!box) return;
        box.innerHTML = '';
        if (state.segments.length === 0) {
            const hint = document.createElement('div');
            hint.className = C.status;
            hint.style.textAlign = 'center';
            hint.style.padding = '8px';
            hint.textContent = '暂无时间段，将下载整段 (' + safeName(state.fileName || titleName()) + '01)';
            box.appendChild(hint);
            return;
        }
        state.segments.forEach(function (seg, i) {
            const row = document.createElement('div');
            row.className = C.timeRow;
            row.innerHTML = `
                <span class="${C.itemName}" style="flex:0 0 auto;color:#888;overflow:visible;">${String(i + 1).padStart(2, '0')}</span>
                <input class="${C.timeInput}" inputmode="numeric" maxlength="6" placeholder="起始" value="${escapeHtml(seg.start)}">
                <span class="${C.timeSep}">—</span>
                <input class="${C.timeInput}" inputmode="numeric" maxlength="6" placeholder="结束" value="${escapeHtml(seg.end)}">
                <button class="${C.itemCopy}" type="button" title="上移">↑</button>
                <button class="${C.itemCopy}" type="button" title="下移">↓</button>
                <button class="${C.itemCopy}" type="button" title="删除">✕</button>
            `;
            const inputs = row.querySelectorAll('input');
            const startInp = inputs[0];
            const endInp = inputs[1];

            startInp.addEventListener('input', () => {
                startInp.value = startInp.value.replace(/\D/g, '').slice(0, 6);
                state.segments[i].start = startInp.value;
                // 起始填完 & 结束为空 → 自动 +10min
                if (startInp.value.length === 6 && !endInp.value) {
                    const autoEnd = addMinutes(startInp.value, 10);
                    if (autoEnd) {
                        state.segments[i].end = autoEnd;
                        endInp.value = autoEnd;
                    }
                }
            });

            endInp.addEventListener('input', () => {
                endInp.value = endInp.value.replace(/\D/g, '').slice(0, 6);
                state.segments[i].end = endInp.value;
                // 结束填完 & 起始为空 → 自动 -10min
                if (endInp.value.length === 6 && !startInp.value) {
                    const autoStart = addMinutes(endInp.value, -10);
                    if (autoStart) {
                        state.segments[i].start = autoStart;
                        startInp.value = autoStart;
                    }
                }
            });

            // 三个按钮按顺序: ↑ [0]  ↓ [1]  ✕ [2]
            const btns = row.querySelectorAll('button');
            btns[0].addEventListener('click', () => {
                if (i === 0) return;
                const tmp = state.segments[i - 1];
                state.segments[i - 1] = state.segments[i];
                state.segments[i] = tmp;
                renderSegmentList();
            });
            btns[1].addEventListener('click', () => {
                if (i >= state.segments.length - 1) return;
                const tmp = state.segments[i + 1];
                state.segments[i + 1] = state.segments[i];
                state.segments[i] = tmp;
                renderSegmentList();
            });
            btns[2].addEventListener('click', () => {
                state.segments.splice(i, 1);
                if (state.segments.length === 0) state.segments = [{ start: '', end: '' }];
                renderSegmentList();
            });
            box.appendChild(row);
        });
    }

    function renderTab3() {
        if (!state.selectedUrl) {
            contentEl.innerHTML = `<div class="${C.warn}">⚠️ 请先在嗅探 tab 选择一个视频</div>`;
            return;
        }
        const type = getSelectedType();
        const isM3U8 = type !== 'mp4';
        const typeLabel = isM3U8 ? 'M3U8 (N_m3u8DL-RE)' : 'MP4 (yt-dlp)';
        const urlName = escapeHtml((state.selectedUrl.split('/').pop().split('?')[0] || state.selectedUrl).replace(/\s+/g, ''));
        const n = state.segments.length;
        const timeLine = `<div class="${C.sumLine}">⏱ 时间段: ${n || 1} 段</div>`;
        const pathId = isM3U8 ? 'dl-path' : 'ytdlp-path';
        const pathLabel = isM3U8 ? 'N_m3u8DL-RE 路径' : 'yt-dlp 路径';
        const pathHint = isM3U8 ? 'Termux 可执行文件路径' : 'Termux 可执行文件路径，如 ~/yt-dlp';
        const pathVal = isM3U8 ? getDlPath() : getYtDlpPath();
        const fresh = buildCommand();
        // 只统计真正可执行的下载命令，排除 mkdir 与注释行
        const cmdCount = fresh.split('\n').filter(l => l.trim() && !l.startsWith('#') && !l.startsWith('mkdir')).length;

        contentEl.innerHTML = `
            <div class="${C.summary}">
                <div class="${C.sumLink}">📌 ${urlName}</div>
                <div class="${C.sumLine}">🔧 工具: ${typeLabel}</div>
                ${timeLine}
                <div class="${C.sumLine}">🧵 命令条数: ${cmdCount}</div>
                <div class="${C.sumLine}">📄 文件名: ${escapeHtml(safeName(state.fileName || titleName()))}</div>
            </div>
            <div class="${C.secTitle}"><span class="${C.secTxt}">── ${pathLabel} ──</span><span class="${C.secHint}">${pathHint}</span></div>
            <div class="${C.cfgRow}">
                <input class="${C.cfgInput}" id="${pathId}" value="${escapeHtml(pathVal)}" spellcheck="false">
            </div>
            <div class="${C.prevTitle}">▶ 命令预览（可编辑）</div>
            <textarea class="${C.cmdBox}"></textarea>
            <div class="${C.btnRow}">
                <button class="${C.btn} ${C.btnPrimary}" id="copy-btn">📋 复制</button>
                <button class="${C.btn}" id="download-btn">💾 下载 .txt</button>
            </div>
        `;

        const tb = contentEl.querySelector('.' + C.cmdBox);
        if (state.customCommand && state.lastBuilt === fresh) tb.value = state.customCommand;
        else { tb.value = fresh; state.customCommand = null; state.lastBuilt = fresh; }

        tb.addEventListener('input', () => { state.customCommand = tb.value; });

        const pathInput = contentEl.querySelector('#' + pathId);
        if (pathInput) pathInput.addEventListener('input', () => {
            if (isM3U8) setDlPath(pathInput.value);
            else setYtDlpPath(pathInput.value);
            const fresh = buildCommand();
            state.customCommand = null;
            state.lastBuilt = fresh;
            tb.value = fresh;
        });

        contentEl.querySelector('#copy-btn').addEventListener('click', () => {
            const txt = tb.value;   // 始终取 textarea 当前内容，不用渲染时的闭包快照
            if (!txt.trim()) { showToast('命令为空'); return; }
            copyToClipboard(txt).then(ok => showToast(ok ? '已复制到剪贴板' : '复制失败'));
        });

        contentEl.querySelector('#download-btn').addEventListener('click', () => {
            const txt = tb.value;
            if (!txt.trim()) { showToast('命令为空'); return; }
            downloadTxt(txt, safeName(state.fileName || titleName()) + '.txt');
        });
    }

    // ========== 启动 ==========

    function run() {
        if (_initialized) return;   // 防止 interval / observer 重复触发 run
        _initialized = true;

        // 不在此固化文件名：document-start 时 document.title 多为空，固化会得到 clip。
        // 各处统一用 titleName() 实时兜底。
        state.fileName = '';
        hookPostMessage();                     // 所有 frame 都注册：顶层收 report，iframe 收 reset
        if (IS_TOP) initPanel();               // UI 必须先建好，首轮扫描就会立刻产链接
        setupIframeProcessing();
        startSniffer();
        if (IS_TOP) startWatchdog();
    }

    function startWatchdog() {
        setInterval(() => {
            const host = document.getElementById(_hostId);
            if (host && host.isConnected && shadowRoot && rootEl && rootEl.isConnected) return;
            // 必须先移除旧 host，否则 initPanel 因 id 已存在直接 return → 永远重建失败
            if (host) host.remove();
            shadowRoot = null; rootEl = null; contentEl = null;
            statusEl = null; restoreBtnEl = null;
            initPanel();
        }, 2000);
    }

    function tryRun() {
        if (document.body) {
            run();
            return true;
        }
        return false;
    }

    let _bootObserver = null;
    if (!tryRun()) {
        _bootObserver = new MutationObserver(() => {
            if (tryRun()) {
                if (_bootObserver) { _bootObserver.disconnect(); _bootObserver = null; }
                if (_tryRunIntervalId) { clearInterval(_tryRunIntervalId); _tryRunIntervalId = null; }
            }
        });
        _bootObserver.observe(document.documentElement, { childList: true, subtree: true });
        // 兜底 interval —— 两条成功路径都要清理 observer 和 interval
        _tryRunIntervalId = setInterval(() => {
            if (tryRun()) {
                if (_bootObserver) { _bootObserver.disconnect(); _bootObserver = null; }
                if (_tryRunIntervalId) clearInterval(_tryRunIntervalId);
                _tryRunIntervalId = null;
            }
        }, 1500);
    }
})();