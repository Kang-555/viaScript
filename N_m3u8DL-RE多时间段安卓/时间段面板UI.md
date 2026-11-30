# 时间段面板（Tab 2）UI 文档

> 源文件: `嗅探.user.js` · Tab 索引 `1` · 渲染函数 `renderTab2()` + `renderSegmentList()`

---

## 1. 面板整体结构

```
┌─────────────────────────────────────────────┐
│  [嗅探]  [时间段]  [生成]            [×]    │  ← tabHeader (固定, 非 Tab2 自身)
├─────────────────────────────────────────────┤
│ 📌 [M3U8] video.m3u8                         │  picked  (顶部标题条, 可点切回Tab0)
├─────────────────────────────────────────────┤
│ ── 时间段列表 ──              HHMMSS 6位·整行留空=整段 │  secTitle
│                                             │
│ 01  [______] — [______]  ✕                  │  timeRow × N  (动态列表)
│ 02  [______] — [______]  ✕                  │
│ ...                                         │
│                                             │
│        [ ➕ 添加时间段 ]                    │  timeRow 内含 btn
├─────────────────────────────────────────────┤
│ ── 文件名 ──                                 │  secTitle
│ ┌─────────────────────────────────────────┐ │
│ │ video_title                              │ │  fileInput (textarea)
│ └─────────────────────────────────────────┘ │
├─────────────────────────────────────────────┤
│ 共 X 个 | 嗅探中...                         │  status (底部状态栏, 共享)
└─────────────────────────────────────────────┘
```

---

## 2. HTML 模板（renderTab2 动态生成）

```html
<!-- 外层容器由 renderTab() 设置 contentEl.innerHTML = ... -->

<!-- ① 顶部已选视频条 -->
<div class="{picked}">📌 [${typeLabel}] ${urlName}</div>

<!-- ② 时间段区块 -->
<div class="{secTitle}">
  <span class="{secTxt}">── 时间段列表 ──</span>
  <span class="{secHint}">HHMMSS 6位·整行留空=整段</span>
</div>
<div id="seg-list"></div>   <!-- ← renderSegmentList() 注入 -->
<div class="{timeRow}">
  <button class="{btn}" id="add-seg" type="button">➕ 添加时间段</button>
</div>

<!-- ③ 文件名区块 -->
<div class="{secTitle}">
  <span class="{secTxt}">── 文件名 ──</span>
</div>
<div class="{fileRow}">
  <textarea class="{fileInput}" id="file-name" rows="2"
            placeholder="保存文件名">${fileName}</textarea>
</div>
```

## 3. 时间段行（renderSegmentList 动态生成）

```html
<!-- 每个 seg 生成一行 -->
<div class="{timeRow}">
  <span class="{itemName}"
        style="flex:0 0 auto;color:#888;overflow:visible;">
    ${String(i+1).padStart(2,'0')}      ← 序号 01, 02, ...
  </span>
  <input  class="{timeInput}" inputmode="numeric"
          maxlength="6" placeholder="起始" value="${seg.start}">
  <span  class="{timeSep}">—</span>
  <input  class="{timeInput}" inputmode="numeric"
          maxlength="6" placeholder="结束" value="${seg.end}">
  <button class="{itemCopy}" type="button" title="删除">✕</button>
</div>
```

**空列表时**（segments 被删光），`#seg-list` 内显示：
```html
<div class="{status}" style="text-align:center;padding:8px;">
  暂无时间段，将下载整段 (${fileName}01)
</div>
```

---

## 4. 数据模型

```js
// state.segments: Array<{ start: string, end: string }>
// start/end 均为纯数字字符串，正则清洗后 ≤6 位，最终由 toHMS() 转 "HH:MM:SS"

state.segments = [
  { start: '000010', end: '000030' },   // 第 1 段: 00:00:10 - 00:00:30
  { start: '',        end: ''        },   // 空段 = 下载整段/从头至尾
  ...
];

state.fileName = 'myvideo';   // 文本域实时双向绑定
state.selectedUrl = 'https://...m3u8';
```

**初始化时机**：
- `renderTab2()` 开头若 `segments.length === 0`，自动补 `[{ start:'', end:'' }]`
- 新建或切换选中视频时（`createSnifferItem` 点击 / 手动粘贴），`state.segments = []` 清空

---

## 5. 交互逻辑

| 元素 | 事件 | 行为 |
|------|------|------|
| `.picked` | click | `switchTab(0)` 跳回嗅探列表 |
| `#add-seg` | click | `state.segments.push({start:'',end:''})` → `renderSegmentList()` |
| `.timeInput` (起始) | input | 正则 `/\D/g` 去非数字 → 截前6位 → 写回 `segments[i].start` |
| `.timeInput` (结束) | input | 同上 → 写回 `segments[i].end` |
| 行内 `✕` 按钮 | click | `splice(i,1)`，删光则强制补一个空段 → `renderSegmentList()` |
| `#file-name` | input | 双向写入 `state.fileName`；同时 auto-resize 高度（max 80px） |

**联动**：Tab2 内改动后切到 Tab3，`buildCommand()` 基于最新 `state.segments` + `state.fileName` 生成命令。

---

## 6. CSS 样式（仅 Tab2 用到的类）

```css
/* ---- Tab2 专属 ---- */
.picked    { padding:8px; background:rgba(76,175,80,.1);
             border-bottom:1px solid rgba(255,255,255,.06);
             cursor:pointer; color:#4caf50; font-weight:bold; font-size:11px;
             white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }

.secTitle  { padding:6px 8px; color:#888; font-size:10px;
             border-bottom:1px solid rgba(255,255,255,.06);
             margin-top:4px;
             display:flex; align-items:center; justify-content:space-between; }
.secTxt    { color:#888; }
.secHint   { color:#555; font-size:9px; font-weight:normal; }

.timeRow   { display:flex; align-items:center; justify-content:center;
             gap:8px; padding:4px 8px 8px; }
.timeInput { width:70px; font-family:monospace; font-size:14px; text-align:center;
             color:#fff; border:1px solid rgba(255,255,255,.25); border-radius:3px;
             padding:4px; outline:none; flex-shrink:0;
             background:rgba(255,255,255,.06); }
.timeInput:focus { border-color:#4caf50; }
.timeSep   { color:#888; flex-shrink:0; }

.fileRow   { padding:4px 8px 8px; }
.fileInput { width:100%; padding:6px; background:#0f3460; color:#fff;
             border:1px solid rgba(255,255,255,.15); border-radius:3px;
             font-size:12px; outline:none; box-sizing:border-box; resize:none;
             min-height:30px; max-height:80px; overflow-y:auto; line-height:1.4;
             white-space:pre-wrap; word-break:break-all; }
.fileInput:focus { border-color:#4caf50; }

/* ---- 复用类 ---- */
.btn       { background:transparent; border:1px solid #4caf50; color:#4caf50;
             padding:7px 10px; border-radius:3px; cursor:pointer; font-size:11px;
             -webkit-tap-highlight-color:transparent; touch-action:manipulation; }
.itemCopy  { background:rgba(76,175,80,.25); border:1px solid #4caf50; color:#4caf50;
             font-size:10px; padding:2px 6px; border-radius:3px; cursor:pointer;
             line-height:1.2; }
.status    { padding:4px 8px; border-top:1px solid rgba(255,255,255,.06);
             color:#aaa; font-size:10px; }
.itemName  { font-weight:bold; flex:1; white-space:nowrap; overflow:hidden;
             text-overflow:ellipsis; font-size:11px; }
```

**面板宿主**（所有 Tab 共享，改 UI 尺寸/背景动它）：
```css
.root      { position:fixed; bottom:calc(3px + env(safe-area-inset-bottom));
             left:10px; z-index:999999;
             width:min(340px, calc(100vw - 20px)); max-height:40vh;
             border-radius:6px; border:1px solid #4caf50;
             background:rgba(0,0,0,0.85); color:#fff; font-size:11px;
             font-family:sans-serif; display:flex; flex-direction:column; overflow:hidden;
             backdrop-filter:blur(4px); }
```

---

## 7. 关键代码锚点（便于定位修改）

| 需求 | 位置 | 说明 |
|------|------|------|
| Tab2 整体布局/区块 | L862-907 `renderTab2()` | 改标题/增删区块/调整顺序 |
| 时间段行模板 | L922-945 `renderSegmentList()` | 改输入数量/加选择器/加时间预览 |
| 时间段输入校验 | L933-937 `input` 回调 | `\D` 清洗 + 6 位截断 → 可改为 `HH:MM:SS` 分字段 |
| 空段处理 | L870 / L918-920 | `segments=[]` 自动补 `{start:'',end:''}` |
| 删除行为 | L939-943 | splice 后若 length=0 强制补空段 |
| 文件名双向绑定 | L891-898 | `#file-name` input 事件 + auto-resize |
| 空态提示 | L863-865 | 未选视频时的 warn 替换 |
| CSS 类定义 | L26-68 `CSS_CLASSES` | 新增样式类必须先在这里注册随机前缀 |
| CSS 规则表 | L557-607 | 全部样式集中维护 |
| 命令生成消费端 | L440-501 `buildCommand()` | 改 segments 结构后同步更新 |

---

## 8. 改动速查 Checklist

- [ ] 改布局（增减区块/改顺序） → 改 `renderTab2()` 里的模板字符串 + 对应 CSS
- [ ] 改时间段输入字段（如加结束帧/加描述） → 改 `renderSegmentList()` 模板 + `state.segments` 结构 + `buildCommand()` 消费端
- [ ] 改"添加时间段"按钮样式/位置 → `.btn` CSS + `renderTab2` 里的 timeRow 结构
- [ ] 改删除逻辑（如禁止删到只剩0行） → L939-943 的 splice + 兜底
- [ ] 改文件名输入为单行 → `rows="2"` 改 `rows="1"` / 换 `<input type="text">`
- [ ] 改面板宽度/高度 → `.root` 的 `width` / `max-height`
- [ ] 新增 Tab2 专属 CSS 类 → 先在 `CSS_CLASSES` 加 key，再在 `CSS` 模板写 `.${C.xxx}{...}`
- [ ] 改时间段验证规则 → L434-438 `toHMS()`（生成命令时）+ L933-937 输入时
