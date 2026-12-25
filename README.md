# AI 伴侣

一个跑在本地的中文语音陪伴项目，后端用 Spring Boot，前端 Vue3，再套一层 Electron 做成能满屏溜达的桌面宠物

主要想法是把大模型、语音合成、Live2D / 视频动作、QQ 机器人这几块拼成一个能陪聊、能唱歌、能提醒事情的家伙，全程离线，不依赖任何云服务

## 功能

**聊天**
- 接本地 Ollama，默认走 `qwen3:8b`，换模型只改一行配置
- SSE 流式输出，逐字上屏
- 长期记忆双轨制：手填的画像永久有效，自动提炼的记忆有上限，超了从最早的删
- 会话级队列，群里几个人同时问按先来后到一个个答，不会串台
- 自动识别方言、情绪，配图只按模型自己说的话去挑，挑不到就不发

**联网搜索**
- 只在命中触发词时搜，闲聊短句直接跳过
- 主路径自建爬虫，兜底 Jina Reader
- Bing 结果跑偏时自动切 360，热点类查询会和热搜做交叉匹配
- 事实类问题分两段处理：先抽事实，再让模型转述，禁止改细节

**语音**
- 本地 GPT-SoVITS（SakuraTTS）合成，音色由参考音频决定
- 说话和唱歌各配一套参考音频
- 后端输出成品音频，EQ 和响度统一在服务端处理，多端听感一致

**唱歌 / 点歌**
- 曲库命中直接播副歌，没命中就走 人声分离 → RVC 换音色 → 混伴奏 三件套，转完自动入库
- 音源合并网易云、酷我、咪咕三家，先做歌名匹配，再过一遍歌词校验，宁可说没练过也不放错歌
- 完整版按 55 秒拆成多条语音条发，副歌是单条 30 秒

**QQ 接入**
- OneBot11 协议，协议端用 SnowLuma 或者 NapCat 都行
- 私聊必回，群聊只在被 @ 时说话，没被 @ 有 6% 概率自己插一句，同群 180 秒冷却
- 唱歌默认发语音条，聊天里提到「语音」才用语音，否则纯文字

**桌面宠物**
- 全屏透明置顶窗，角色能在所有屏幕之间走动
- 鼠标穿透，只有角色人形区域接点击
- 一百六十多个动作视频，按需加载，超过 48 个自动卸载最久没用的
- 右键动作面板、跟随角色的隐藏输入条、云朵气泡排队展示、双击开聊天窗

**小工具**
- 待办、便签、番茄钟，存在本地 JSON
- 到点自动提醒，同一时刻多条会合并成一条，不会被覆盖

## 技术栈

| 层 | 用的什么 |
| --- | --- |
| 后端 | Spring Boot 2.7 / JDK 17 / Java HttpClient |
| 模型 | Ollama（Qwen3 8B） |
| 语音 | GPT-SoVITS / SakuraTTS |
| 换音色 | RVC v2 + Demucs 人声分离 |
| 前端 | Vue 3 + Vite 6 |
| 桌宠 | Electron 33 + electron-packager |
| 立绘 | pixi-live2d-display（Cubism 3） |
| 协议 | OneBot11（SnowLuma / NapCat） |

## 目录结构

```
AICompany/
├─ src/main/java/com/lky/
│  ├─ controller/      ChatController 对话、QqController QQ、SongController 点歌、ToolController 待办
│  ├─ service/         Ollama 调用、Prompt 拼装、WebSearch 检索、Tts 合成、SongLibrary 曲库、OneBot 收发
│  └─ model/           ChatRequest、HistoryItem、Profile、ToolItem
├─ src/main/resources/application.yml    主配置
├─ config/application.yml                本机覆盖配置（不入库，放 token）
├─ frontend/
│  ├─ src/             App.vue、VideoStage 动作、Live2DStage 立绘、ToolsPanel 工具
│  ├─ electron/        main.cjs 主进程、preload.cjs
│  └─ public/          pet 动作视频、live2d 模型、贴纸、songs 曲库（不入库）
├─ data/               聊天记录、记忆、待办（不入库）
└─ pom.xml
```

## 跑起来

**1. 模型**

```bash
ollama pull qwen3:8b
ollama serve          # 默认 11434
```

**2. 后端**

```bash
mvn package
java -jar target/AICompany-1.0-SNAPSHOT.jar     # 8081
```

**3. 语音（可选）**

起 SakuraTTS，默认地址 `http://127.0.0.1:9880/tts`，然后在 `application.yml` 里把 `tts.http.ref-audio` 和 `prompt-text` 指向自己的参考音频和对应文本

参考音频建议控制 8 秒以内，太长会触发内部超时

**4. 网页版**

```bash
cd frontend
npm install
npm run dev        # 开发
npm run build      # 打包静态文件
```

**5. 桌面宠物**

```bash
cd frontend
npm run pet        # 构建后直接跑
npm run pack       # 打成 exe，产物在 release/
```

**6. QQ 机器人（可选）**

协议端起好之后

- HTTP 服务端口填 `3000`
- HTTP 上报地址填 `http://127.0.0.1:8081/api/qq/event`
- accessToken 写进 `config/application.yml` 的 `qq.token`

## 配置说明

关键项都在 `src/main/resources/application.yml`

| 配置 | 说明 |
| --- | --- |
| `ollama.model` | 换模型只改这里 |
| `ollama.repeat-penalty` 等 | 8B 容易复读，三项惩罚一起压 |
| `history.recent` / `history.max` | 喂给模型的条数 / 落盘保留条数 |
| `memory.max` | 自动记忆上限，画像不占额度 |
| `tts.http.*` | 语音服务地址、参考音频、提示文本 |
| `qq.napcat-url` / `token` | 协议端地址和令牌 |
| `qq.group.chat-probability` | 群里主动插话的概率，0 就是只在被 @ 时说话 |

## 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/chat` | 对话，SSE 流式 |
| POST | `/api/tts` | 合成语音，返回音频字节 |
| GET | `/api/state` | 模型状态、消息数、记忆数 |
| GET/DELETE | `/api/history` | 聊天记录读写 |
| GET/DELETE | `/api/memory` | 长期记忆读写 |
| PUT | `/api/profile` | 保存用户画像 |
| GET/POST | `/api/tools/*` | 待办、便签、到点提醒 |
| GET | `/api/song/candidates` | 点歌候选 |
| POST | `/api/song/build` | 触发转换 |
| GET | `/api/song/jobs/{id}` | 转换进度 |
| POST | `/api/qq/event` | OneBot11 事件上报 |
| GET | `/api/qq/status` | QQ 链路状态 |

## 说明

- 仓库里不放打包好的 exe，也不放版权歌曲，`.gitignore` 已经把 `frontend/release/`、`frontend/public/songs/`、`data/`、`config/` 排除掉了
- `config/application.yml` 里会有访问令牌，所以整个目录不入库，换机器请自己新建
- 唱歌用的音源来自公开接口，仅供本地自娱，别拿去做分发
