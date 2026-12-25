<script setup>
import { markRaw, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import VideoStage from './components/VideoStage.vue'
import ToolsPanel from './components/ToolsPanel.vue'
// 想换回 Live2D 或贴纸小人：把这里和下面模板一起换回 Live2DStage / StickerStage

const messages = ref([])
const input = ref('')
const sending = ref(false)
const drawerOpen = ref(false)
const toolsOpen = ref(false)
const chatEl = ref(null)
const savingProfile = ref(false)
const profileStatus = ref('')
const voiceOn = ref(localStorage.getItem('voiceOn') === '1')
const stageRef = ref(null)

// 桌宠模式：Electron 那个全屏透明窗用 ?pet=1 打开，只留她和一个气泡
// 聊天、语音、情绪、点歌全是同一套逻辑，这里只是少画一些界面
const petMode = new URLSearchParams(location.search).has('pet')
const petOffset = reactive({ x: 0, y: 0 })
const petBubble = ref('')
const petInput = ref('')
let petBubbleTimer = null
// 历史记录拉下来的时候别把她上次说的话又弹一遍
let petBubbleReady = false

// 气泡跟着她走，拖动时靠 stage 报上来的偏移量对齐
// 她走到屏幕右半边就把气泡翻到左边，免得半个气泡被屏幕边切掉
const petFlip = ref(false)

function onStageMove(x, y) {
  petOffset.x = x
  petOffset.y = y
  petFlip.value = x > 40
}

function openChatWindow() {
  if (window.petAPI) window.petAPI.openChat()
}

// 桌宠模式下直接打字：走的是同一套 send，跟聊天窗里发消息完全一样
function sendPetInput() {
  const text = petInput.value.trim()
  if (!text || sending.value) return
  petInput.value = ''
  send(text)
  // 发完就把窗口还回不可聚焦，免得下次点她把你正在用的窗口顶掉
  petFocus(false)
  petSayTouch()
}

const petSayVisible = ref(false)
let petSayTimer = null
// 两分钟没人理她就把输入条收起来，桌面干干净净
const PET_SAY_IDLE = 120000

// 有人理她就重新开始计时，一直在互动就一直不收起
function petSayTouch() {
  if (!petSayVisible.value) return
  if (petSayTimer) clearTimeout(petSayTimer)
  petSayTimer = setTimeout(petSayHide, PET_SAY_IDLE)
}

function petSayShow() {
  petSayVisible.value = true
  nextTick(reportSayBox)
  petSayTouch()
}

function petSayHide() {
  if (petSayTimer) {
    clearTimeout(petSayTimer)
    petSayTimer = null
  }
  if (!petSayVisible.value) return
  petSayVisible.value = false
  // 收起来顺手把焦点也还回去，别把键盘锁在一个看不见的框里
  petFocus(false)
}

const petSayRef = ref(null)

// 输入条在她脑袋上方，不在这圈热区里。单独报一块给主进程，鼠标移过去才不会穿透
// 收起来的时候报空，那块地方就该整片穿透过去
function reportSayBox() {
  if (!petMode || !window.petAPI || !window.petAPI.setSayBox) return
  const el = petSayRef.value
  if (!petSayVisible.value || !el) {
    window.petAPI.setSayBox(null)
    return
  }
  const box = el.getBoundingClientRect()
  window.petAPI.setSayBox({
    left: box.left,
    top: box.top,
    right: box.right,
    bottom: box.bottom,
  })
}

// 窗口平时是不可聚焦的，不然点她一下就把你正在用的窗口抢走
// 只有真要在输入框里打字时才临时放开，打完还回去
function petFocus(on) {
  if (window.petAPI && window.petAPI.focusSelf) window.petAPI.focusSelf(on)
  const el = petSayRef.value && petSayRef.value.querySelector('input')
  if (on) {
    petSayTouch()
    // 窗口刚拿到焦点那一下，点击不会自动落到 input 上，手动补几次
    const grab = () => {
      const target = petSayRef.value && petSayRef.value.querySelector('input')
      if (target) target.focus()
    }
    grab()
    setTimeout(grab, 60)
    setTimeout(grab, 200)
  } else if (el && document.activeElement === el) {
    el.blur()
  }
  reportSayBox()
}

// 她走动、拖动、窗口缩放的时候输入条位置都会变，跟着重新报
watch(petOffset, () => reportSayBox())

// 她的话一条一个气泡，输出快的时候前一条还没看完就被顶掉了
// 所以排成一条队：每条至少停够阅读时间，收起来歇一下再换下一条
const PET_BUBBLE_QUEUE_MAX = 8
const petBubbleQueue = []
let petBubbleShowing = null

// 按字数估阅读时间，短句停 2.6 秒，长句最多停 9 秒
function petBubbleHold(text) {
  const count = [...(text || '')].length
  return Math.min(9000, Math.max(2600, 1500 + count * 140))
}

// 气泡不能太大，长回复掐一段，想细看就双击开聊天窗
function petBubbleRender(bubble) {
  const text = (bubble.text || '').trim()
  if (!text) return false
  petBubble.value = text.length > 110 ? text.slice(0, 110) + '…' : text
  return true
}

function petBubbleSchedule() {
  if (petBubbleTimer) clearTimeout(petBubbleTimer)
  petBubbleTimer = setTimeout(() => {
    petBubble.value = ''
    petBubbleShowing = null
    petBubbleTimer = setTimeout(petBubbleNext, 320)
  }, petBubbleHold(petBubble.value))
}

function petBubbleNext() {
  if (petBubbleShowing || !petBubbleQueue.length) return
  const bubble = petBubbleQueue.shift()
  petBubbleShowing = bubble
  petSayTouch()
  if (!petBubbleRender(bubble)) {
    petBubbleShowing = null
    petBubbleNext()
    return
  }
  petBubbleSchedule()
}

// 新的一句话进队等着；要是它就是正在显示那条（回复是一段段填进来的），
// 那就地更新文字顺便续上时间，别当成新的一条重头排队
function petBubblePush(bubble) {
  if (petBubbleShowing === bubble) {
    if (!petBubbleRender(bubble)) return
    petBubbleSchedule()
    petSayTouch()
    return
  }
  if (petBubbleQueue.includes(bubble)) return
  if (petBubbleQueue.length >= PET_BUBBLE_QUEUE_MAX) petBubbleQueue.shift()
  petBubbleQueue.push(bubble)
  petBubbleNext()
}

// 盯最后一条她的话，文字变了（还在生成）就更新，换了新的一条就排队
watch(
  () => {
    const last = messages.value[messages.value.length - 1]
    if (!last || last.role !== 'assistant') return ''
    return messages.value.length + '|' + (last.text || '')
  },
  (key) => {
    if (!petMode || !petBubbleReady || !key) return
    const last = messages.value[messages.value.length - 1]
    if (!last || !last.text || last.error) return
    petBubblePush(last)
    // 她在说话，说明这会儿正在互动，输入条别急着收
    petSayTouch()
  },
)

// 舞台上的形象跟着声音张嘴、跟着情绪换表情
function stageSpeak(on) {
  if (stageRef.value) stageRef.value.setSpeaking(on)
}

// 表情图的名字是 情绪_哈希.webp，前缀正好当表情名用
function stageEmotion(sticker) {
  if (!stageRef.value || !sticker) return
  stageRef.value.setEmotion(String(sticker).split('_')[0])
}

let speakToken = 0
let currentAudio = null
let currentSources = []
let currentResolve = null

// 拼唱腔要用 Web Audio 解码、剪静音，所以留一个全局上下文
let audioCtx = null

function getAudioCtx() {
  const Ctor = window.AudioContext || window.webkitAudioContext
  if (!Ctor) return null
  if (!audioCtx) {
    audioCtx = new Ctor()
  }
  return audioCtx
}

function toggleVoice() {
  voiceOn.value = !voiceOn.value
  localStorage.setItem('voiceOn', voiceOn.value ? '1' : '0')
  if (!voiceOn.value) {
    stopSpeaking()
  } else {
    getAudioCtx()
  }
}

function stopSpeaking() {
  speakToken++
  if (currentAudio) {
    try {
      currentAudio.pause()
    } catch (e) {
      // 暂停失败无所谓
    }
    currentAudio = null
  }
  if (currentSources.length) {
    currentSources.forEach((source) => {
      try {
        source.stop()
      } catch (e) {
        // 已经停了
      }
    })
    currentSources = []
  }
  if (currentResolve) {
    const resolve = currentResolve
    currentResolve = null
    resolve()
  }
  messages.value.forEach((item) => {
    item.playing = false
  })
}

// 显示上不留句号，但合成时补一个句末标点，否则朗读会戛然而止、很生硬
function speakText(text) {
  const clean = (text || '').trim().replace(/[，,、；;：:]+$/, '')
  if (!clean) return ''
  return /[。！？!?…]$/.test(clean) ? clean : clean + '。'
}

// 语音服务一次只能合成一句，几条同时打过去会撞 409、重试反而更慢
// 这里排成一条队，一句好了再发下一句
let ttsChain = Promise.resolve()
function enqueueTts(task) {
  const run = ttsChain.then(task, task)
  ttsChain = run.then(() => {}, () => {})
  return run
}

// 一句话一确定就先合成，不等整段回复结束，省掉后面的等待
function prepareVoice(bubble, force) {
  if ((!voiceOn.value && !force) || !bubble.text || bubble.error || bubble.audioPromise) return
  if (bubble.sing) {
    prepareSing(bubble)
    return
  }
  bubble.audioState = 'loading'
  const text = bubble.text
  const say = speakText(text)
  bubble.audioPromise = enqueueTts(() => withRetry(() => requestTts(say, false), 2))
    .then(async (blob) => {
      // 合成期间这句话被改写或拆开了，丢这份，按新文字重来
      if (bubble.text !== text) {
        bubble.audioPromise = null
        bubble.audioState = ''
        prepareVoice(bubble)
        return
      }
      bubble.audioUrl = URL.createObjectURL(blob)
      bubble.duration = await audioDuration(bubble.audioUrl)
      bubble.audioState = 'ready'
    })
    .catch(() => {
      bubble.audioState = 'failed'
    })
}

// 合成偶发 409/503，等一小会儿再试，别直接让整句哑掉
async function withRetry(task, times) {
  let lastError
  for (let i = 0; i < times; i++) {
    try {
      return await task()
    } catch (e) {
      lastError = e
      await pause(300 + i * 400)
    }
  }
  throw lastError
}

// 唱：一句一句来。GPT-SoVITS 靠上下文才有语气，切太碎会很机械
// 句间留一点停顿当拍子，每四句多停一下当换气
const CHANT_LEAD = 0.28
const CHANT_BREATH = 0.22
// 整句升一点降一点，做出句与句之间的起伏；超过 5% 就开始跑调了
const CHANT_RATES = [1, 1.02, 1.05, 1.07, 1.05, 1.02, 1, 0.97]
// 一句最多 12 个字，再长一口气念不完
const CHANT_LINE_CHARS = 12
// 最多 24 句，别让一首歌唱到天荒地老
const CHANT_MAX_LINES = 24

// 把歌词切成一句一句：先按标点断开，过长的再按字数补断
function chantLines(text) {
  const clean = (text || '').replace(/[（(][^）)]*[）)]/g, '').replace(/[～~]/g, '').trim()
  const parts = clean
    .split(/[，,、。！？!?…；;\s/／·]+/)
    .map((item) => item.trim())
    .filter(Boolean)
  const lines = []
  for (const part of parts) {
    const chars = [...part]
    for (let i = 0; i < chars.length; i += CHANT_LINE_CHARS) {
      lines.push({ text: chars.slice(i, i + CHANT_LINE_CHARS).join('') })
      if (lines.length >= CHANT_MAX_LINES) {
        return lines
      }
    }
  }
  return lines
}

function requestTts(text, sing) {
  return fetch('/api/tts', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ text, sing: !!sing }),
  }).then((res) => {
    if (!res.ok) throw new Error('tts ' + res.status)
    return res.blob()
  })
}

// 限流跑任务：本地模型是一个一个合成的，一次发几十个请求只会排队
async function mapLimit(items, limit, task) {
  const results = new Array(items.length)
  let cursor = 0
  const runners = []
  for (let i = 0; i < Math.min(limit, items.length); i++) {
    runners.push((async () => {
      while (true) {
        const index = cursor++
        if (index >= items.length) return
        results[index] = await task(items[index], index)
      }
    })())
  }
  await Promise.all(runners)
  return results
}

// 一句合成失败就再试一次；还失败就跳过，别让整首歌直接哑掉
async function singLine(line) {
  for (let attempt = 0; attempt < 2; attempt++) {
    try {
      return await requestTts(line.text, true)
    } catch (e) {
      if (attempt === 1) {
        return null
      }
      await pause(500)
    }
  }
  return null
}

function prepareSing(bubble) {
  const lines = chantLines(bubble.text)
  if (!lines.length) {
    bubble.audioState = 'failed'
    return
  }
  bubble.audioState = 'loading'
  const text = bubble.text
  // 每句一个坑：合成完就填上，播的时候按顺序取，没填满就等
  const jobs = lines.map(() => ({ buffer: null, url: '', done: null, mark: null }))
  jobs.forEach((job) => {
    job.done = new Promise((resolve) => {
      job.mark = resolve
    })
  })
  // 数组放进响应式对象会被代理，AudioBuffer 一代理就塞不进音源节点
  bubble.singJobs = markRaw(jobs)

  // 第一个音好了就开唱，后面的边唱边合
  let markReady = null
  bubble.audioPromise = new Promise((resolve) => {
    markReady = resolve
  })
  let finished = 0
  // 兜底：一直合不出来就显示文字，别让“语音生成中”挂在那
  const guard = setTimeout(() => {
    if (!bubble.audioUrl) {
      bubble.audioState = 'failed'
      markReady()
    }
  }, 45000)
  const settle = () => {
    finished++
    if (bubble.text !== text) {
      markReady()
      return
    }
    if (bubble.audioUrl) return
    const first = jobs.find((job) => job.buffer)
    if (first) {
      clearTimeout(guard)
      bubble.audioUrl = first.url
      bubble.audioState = 'ready'
      markReady()
      return
    }
    // 前面几个音都废了，等全部唱完再下结论
    if (finished === jobs.length) {
      clearTimeout(guard)
      bubble.audioState = 'failed'
      markReady()
    }
  }
  jobs.forEach((job) => job.done.then(settle))

  // 本地模型一次只能合一句：并行两个会有半个撞 409 直接哑掉，所以排成一队
  mapLimit(lines, 1, async (line, index) => {
    const job = jobs[index]
    try {
      const blob = await singLine(line)
      if (blob && bubble.text === text) {
        const ctx = getAudioCtx()
        if (ctx) {
          job.buffer = trimBuffer(ctx, await ctx.decodeAudioData(await blob.arrayBuffer()))
          job.url = URL.createObjectURL(blob)
        }
      }
    } catch (e) {
      // 这句废了就跳过，别把整首带下去
    } finally {
      job.mark()
    }
  })
}

// 剪掉一段 mp3 两头的静音，接起来才不留缝
function trimBuffer(ctx, buffer) {
  const range = trimRange(buffer)
  const length = range.end - range.start
  if (length <= 0) return buffer
  const out = ctx.createBuffer(buffer.numberOfChannels, length, buffer.sampleRate)
  for (let ch = 0; ch < buffer.numberOfChannels; ch++) {
    out.getChannelData(ch).set(buffer.getChannelData(ch).subarray(range.start, range.end))
  }
  return out
}

// 找出一段里真正有人声的起止位置，留一点点余量，别把字头切掉
function trimRange(buffer) {
  const data = buffer.getChannelData(0)
  const threshold = 0.006
  const margin = Math.round(buffer.sampleRate * 0.015)
  let start = 0
  let end = data.length
  while (start < end && Math.abs(data[start]) < threshold) start++
  while (end > start && Math.abs(data[end - 1]) < threshold) end--
  if (start >= end) return { start: 0, end: data.length }
  return { start: Math.max(0, start - margin), end: Math.min(data.length, end + margin) }
}

// 按顺序播放：合成可能已经在并行跑了，这里只管排队
async function voiceMessages(bubbles, force) {
  // force：唱歌这类必须出声的，语音开关关着也要合成播放
  if ((!voiceOn.value && !force) || !bubbles.length) return
  const token = speakToken
  for (const bubble of bubbles) {
    if (token !== speakToken) return
    if (!bubble.text || bubble.error) continue
    prepareVoice(bubble, force)
    if (bubble.audioPromise) {
      await bubble.audioPromise.catch(() => {})
    }
    if (token !== speakToken) return
    if (!bubble.audioUrl) continue
    // 句间停一下再开口，别像机器连着念
    await pause(120 + Math.random() * 220)
    if (token !== speakToken) return
    await playBubble(bubble, token)
  }
}

function pause(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function audioDuration(url) {
  return new Promise((resolve) => {
    const probe = new Audio(url)
    const done = () => resolve(Number.isFinite(probe.duration) ? Math.round(probe.duration) : 0)
    probe.onloadedmetadata = done
    probe.onerror = () => resolve(0)
    setTimeout(done, 1200)
  })
}

async function playBubble(bubble, token) {
  if (bubble.singJobs) {
    return playSingJobs(bubble, token)
  }
  if (!bubble.audioUrl) {
    return
  }
  bubble.playing = true
  stageSpeak(true)
  await playAudio(bubble.audioUrl, token, bubble.song, bubble.range)
  stageSpeak(false)
  bubble.playing = false
}

// 唱：合好一个音就排一个到时间轴上，不用等整首合完
async function playSingJobs(bubble, token) {
  const ctx = getAudioCtx()
  if (!ctx) return
  // 上下文没解锁（还没在页面上点过）就先等一等，不然播了也没声
  await Promise.race([ctx.resume().catch(() => {}), pause(300)])
  if (token !== speakToken) return
  const input = chantChain(ctx)
  const startedAt = ctx.currentTime
  let startAt = 0
  bubble.playing = true
  stageSpeak(true)
  try {
    for (let index = 0; index < bubble.singJobs.length; index++) {
      const buffer = await bubble.singJobs[index].done.then(() => bubble.singJobs[index].buffer)
      if (token !== speakToken) break
      if (!buffer) continue
      // 每句换个调，播放速率同时改音高和速度，5% 以内听不出变快
      const rate = CHANT_RATES[index % CHANT_RATES.length]
      const source = ctx.createBufferSource()
      source.buffer = buffer
      source.playbackRate.value = rate
      source.connect(input)
      const when = Math.max(ctx.currentTime + 0.03, startAt)
      source.start(when)
      currentSources.push(source)
      // 句间留拍子，每四句多喘一口
      const breath = CHANT_LEAD + (index % 4 === 3 ? CHANT_BREATH : 0)
      startAt = when + buffer.duration / rate + breath
      // 时长随唱随长，把已经排上的先算进去
      bubble.duration = Math.round(startAt - startedAt)
    }
    // 等最后一个音唱完
    const rest = (startAt - ctx.currentTime) * 1000
    if (rest > 0) {
      await pauseForToken(rest, token)
    }
  } finally {
    stageSpeak(false)
    bubble.playing = false
    currentSources = []
  }
}

// 能随时被打断的等待
function pauseForToken(ms, token) {
  return new Promise((resolve) => {
    const startedAt = Date.now()
    const tick = setInterval(() => {
      if (token !== speakToken || Date.now() - startedAt >= ms) {
        clearInterval(tick)
        resolve()
      }
    }, 100)
  })
}

// 唱腔专用：低通把字和字之间的缝糊一下，再加一点混响，听着像在屋里唱而不是贴脸念
let reverbBuffer = null

function reverbImpulse(ctx) {
  if (reverbBuffer) return reverbBuffer
  const rate = ctx.sampleRate
  const length = Math.round(rate * 0.9)
  const impulse = ctx.createBuffer(2, length, rate)
  for (let ch = 0; ch < 2; ch++) {
    const data = impulse.getChannelData(ch)
    for (let i = 0; i < length; i++) {
      data[i] = (Math.random() * 2 - 1) * Math.pow(1 - i / length, 2.4)
    }
  }
  reverbBuffer = impulse
  return impulse
}

function chantChain(ctx) {
  // 每个音都从这一个入口进，EQ、低通、混响共用同一条链，接缝才不会跳
  const input = ctx.createGain()
  // 亮度和说话那条保持一致：低频收 3.5dB、3.5kHz 往上抬 2.5dB
  const rumble = ctx.createBiquadFilter()
  rumble.type = 'lowshelf'
  rumble.frequency.value = 300
  rumble.gain.value = -3.5
  const air = ctx.createBiquadFilter()
  air.type = 'highshelf'
  air.frequency.value = 3500
  air.gain.value = 2.5
  // 低通原来卡在 3000，正好会把刚抬起来的高频削掉，抬到 4500 只糊接缝不捂亮
  const lowpass = ctx.createBiquadFilter()
  lowpass.type = 'lowpass'
  lowpass.frequency.value = 4500
  lowpass.Q.value = 0.7
  const dry = ctx.createGain()
  dry.gain.value = 0.9
  const wet = ctx.createGain()
  wet.gain.value = 0.22
  const convolver = ctx.createConvolver()
  convolver.buffer = reverbImpulse(ctx)
  input.connect(rumble)
  rumble.connect(air)
  air.connect(lowpass)
  lowpass.connect(dry)
  dry.connect(ctx.destination)
  lowpass.connect(convolver)
  convolver.connect(wet)
  wet.connect(ctx.destination)
  return input
}

// 说话专用：模型出来的声音低频偏重、超高频偏薄
// 播的时候把 300Hz 以下的轰隆收掉、3.5kHz 往上轻抬，响度基本不变（实测 ±0.2dB）
let talkInput = null

function talkChain(ctx) {
  if (talkInput) return talkInput
  const input = ctx.createGain()
  const rumble = ctx.createBiquadFilter()
  rumble.type = 'lowshelf'
  rumble.frequency.value = 300
  rumble.gain.value = -3.5
  const air = ctx.createBiquadFilter()
  air.type = 'highshelf'
  air.frequency.value = 3500
  air.gain.value = 2.5
  input.connect(rumble)
  rumble.connect(air)
  air.connect(ctx.destination)
  talkInput = input
  return input
}

function playAudio(url, token, raw, range) {
  return new Promise((resolve) => {
    const audio = new Audio(url)
    let watch = null
    let mediaSource = null
    currentAudio = audio
    currentResolve = resolve
    // 成品歌曲不过 EQ：试听什么样就播什么样
    const ctx = raw ? null : getAudioCtx()
    if (ctx) {
      try {
        mediaSource = ctx.createMediaElementSource(audio)
        mediaSource.connect(talkChain(ctx))
        // 必须留引用，否则节点被 GC 掉，声音播一半就断
        currentSources.push(mediaSource)
        ctx.resume().catch(() => {})
      } catch (e) {
        mediaSource = null
      }
    }
    const done = () => {
      if (watch) {
        clearInterval(watch)
        watch = null
      }
      if (currentAudio === audio) {
        currentAudio = null
      }
      if (currentResolve === resolve) {
        currentResolve = null
      }
      resolve()
    }
    audio.onended = done
    audio.onerror = done
    // 只唱副歌：跳进去，播到结尾就停
    if (range) {
      audio.onloadedmetadata = () => {
        if (audio.currentTime < range.start) {
          audio.currentTime = range.start
        }
      }
    }
    audio.play().catch(done)
    // 新消息或关掉语音时，这条要立刻停
    watch = setInterval(() => {
      if (token !== speakToken) {
        audio.pause()
        done()
      } else if (range && audio.currentTime >= range.end) {
        audio.pause()
        done()
      }
    }, 250)
  })
}

// 点气泡：播放/暂停。手动播放会打断自动连播
function togglePlay(bubble) {
  if (!bubble.audioUrl) return
  if (bubble.playing) {
    stopSpeaking()
    return
  }
  stopSpeaking()
  playBubble(bubble, speakToken)
}

const state = reactive({ online: false, model: '', messageCount: 0 })
const profile = reactive({
  nickname: '',
  tone: '温和、自然',
  relationship: '朋友',
  interestsText: '',
  avoidText: '',
  notes: '',
})

onMounted(async () => {
  await refreshState()
  await loadHistory()
  await loadSongs()
  // 等这轮 watch 回调跑完再放行，不然历史里最后一句会当新消息弹出气泡
  await nextTick()
  petBubbleReady = true
  // 待办到点检查：每半分钟问一次后端，有该提醒的就弹出来念一句
  checkDue()
  dueTimer = setInterval(checkDue, 30000)
  if (petMode) {
    await nextTick()
    reportSayBox()
    window.addEventListener('resize', reportSayBox)
  }
})

onBeforeUnmount(() => {
  if (dueTimer) clearInterval(dueTimer)
  window.removeEventListener('resize', reportSayBox)
})

// 曲库里是提前用 RVC 转好的成品（有旋律、有伴奏），点到了直接播，别再让模型念歌词
const songs = ref([])

async function loadSongs() {
  try {
    const res = await fetch('/songs/index.json')
    if (!res.ok) return
    songs.value = await res.json()
  } catch (e) {
    // 没有曲库就退回念白
  }
}

function findSong(text) {
  const clean = text.replace(/[\s《》「」“”"'、,，]/g, '')
  return songs.value.find((song) => (song.alias || [song.name]).some((key) => clean.includes(key))) || null
}

// 默认只唱副歌，说了“完整/整首”才放全曲
function wantsFullSong(text) {
  return /完整|整首|全曲|全首|唱完|从头|全部|一整套/.test(text)
}

async function playLibrarySong(song, full) {
  const bubble = reactive({ role: 'assistant', text: `行 唱《${song.name}》`, song: true, songName: song.name })
  messages.value.push(bubble)
  const clip = !full && Array.isArray(song.chorus) ? { start: song.chorus[0], end: song.chorus[1] } : null
  if (clip) {
    bubble.range = clip
  }
  bubble.audioUrl = '/songs/' + song.file
  bubble.duration = await audioDuration(bubble.audioUrl)
  if (clip) {
    bubble.duration = Math.round(clip.end - clip.start)
  }
  bubble.audioState = 'ready'
  scrollBottom()
  // 记一笔“我刚唱过”，不然下一轮它不记得自己唱了什么
  fetch('/api/event', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ text: `（${full ? '唱完了整首' : '唱了一小段'}《${song.name}》）` }),
  }).catch(() => {})
  await playBubble(bubble, speakToken)
  bubble.playing = false
}

// 点歌得说清是哪首：书名号里的，或者“唱首/来一首 X”。
// 只带一个“唱”字不算，“你唱的不错”这种是在夸人，交给模型接
const SONG_NOISE = ['歌', '首歌', '一首', '音乐', '曲子', '歌曲', '那个', '这个', '什么']
// “随便唱一首你拿手的”这类没点名具体歌，别把后面半句当歌名去搜
const SONG_ANY = /拿手|随便|都行|啥都|什么都|任何|你选|你挑|你定|来吧|听听|一个|一段/

function songRequest(text) {
  const quoted = text.match(/[《「“"]([^》」”"]{1,20})[》」”"]/)
  if (quoted && /唱|来|听/.test(text)) {
    return quoted[1].trim()
  }
  const hit = text.match(/(?:唱|来)\s*(?:一|1)?\s*(?:首|个|段|支)\s*([^\s，,。！!？?吧呗呀啊哦啦]{1,20})/)
  if (!hit) return ''
  const word = hit[1].replace(/^[的得]/, '').trim()
  if (!word || word.length > 20 || SONG_NOISE.includes(word)) return ''
  // “唱首歌听听”会被截成“歌听听”，这种是没点名，直接当没指定
  if (/^[歌曲首调]/.test(word) || SONG_ANY.test(word)) return ''
  return word
}

// 有没有“唱”的意图：不点名也要唱，别退回去念白
function singIntent(text) {
  return /唱首歌|唱一首|唱个|唱一段|唱一下|给我唱|唱来听|来一首|来首|唱首|随便唱|唱吧|唱歌/.test(text)
}

function fmtSeconds(seconds) {
  const total = Math.round(seconds || 0)
  return Math.floor(total / 60) + ':' + String(total % 60).padStart(2, '0')
}

function fetchCandidates(keyword) {
  return fetch('/api/song/candidates?name=' + encodeURIComponent(keyword)).then((res) => {
    if (!res.ok) throw new Error('candidates ' + res.status)
    return res.json()
  })
}

// 曲库里没有：先把搜到的版本列出来让人挑，别直接让模型念一首没伴奏的
async function openSongPicker(keyword, full) {
  const bubble = reactive({
    role: 'assistant',
    text: `《${keyword}》我还没练过`,
    songPick: true,
    pickState: 'searching',
    keyword,
    full: !!full,
    candidates: [],
  })
  messages.value.push(bubble)
  scrollBottom()
  try {
    let list = (await fetchCandidates(keyword)).candidates || []
    // “周杰伦的晴天”这种带歌手的，搜不到就只拿“的”后面的歌名再搜一次
    if (!list.length && keyword.includes('的')) {
      const tail = keyword.split('的').pop().trim()
      const again = tail ? (await fetchCandidates(tail)).candidates || [] : []
      if (again.length) {
        list = again
        bubble.keyword = tail
      }
    }
    bubble.candidates = list.slice(0, 6)
    if (bubble.candidates.length) {
      bubble.pickState = 'ready'
      bubble.text = `《${bubble.keyword}》我还没练过 这里哪个是`
    } else {
      bubble.pickState = 'empty'
      bubble.text = `没搜到《${keyword}》 换个名字 或者让我随便唱`
    }
  } catch (e) {
    bubble.pickState = 'empty'
    bubble.text = '搜歌搜不动了 网络好像不太行'
  }
  scrollBottom()
}

// 挑好了：后端去下音源、分离、换音色，这边隔几秒问一次进度，转好了直接放
async function chooseSong(bubble, item) {
  bubble.chosen = item.name + ' - ' + item.artist
  bubble.step = '去下音源'
  bubble.pickState = 'building'
  let job = null
  try {
    const res = await fetch('/api/song/build', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name: bubble.keyword, id: String(item.id) }),
    })
    if (!res.ok) throw new Error('build ' + res.status)
    job = await res.json()
  } catch (e) {
    bubble.pickState = 'empty'
    bubble.text = '转换排不上队 待会儿再试'
    return
  }
  const startedAt = Date.now()
  while (Date.now() - startedAt < 15 * 60 * 1000) {
    await pause(3000)
    let state = null
    try {
      const res = await fetch('/api/song/jobs/' + job.id)
      if (!res.ok) continue
      state = await res.json()
    } catch (e) {
      continue
    }
    if (state.step) bubble.step = state.step
    if (state.status === 'done') {
      // 转好了顺手入库，下次点同名直接播，不用再转
      const fresh = { name: bubble.keyword, file: state.file, alias: [bubble.keyword] }
      songs.value.push(fresh)
      // 后端入库时算好了副歌区间，重读一次索引拿它，默认就唱副歌
      await loadSongs()
      const built = songs.value.find((item) => item.file === state.file) || fresh
      const clip = bubble.full || !Array.isArray(built.chorus)
        ? null
        : { start: built.chorus[0], end: built.chorus[1] }
      bubble.songPick = false
      bubble.song = true
      bubble.songName = bubble.keyword
      bubble.text = `行 唱《${bubble.keyword}》`
      bubble.audioUrl = '/songs/' + state.file
      bubble.duration = await audioDuration(bubble.audioUrl)
      if (clip) {
        bubble.range = clip
        bubble.duration = Math.round(clip.end - clip.start)
      }
      bubble.audioState = 'ready'
      scrollBottom()
      await playBubble(bubble, speakToken)
      bubble.playing = false
      return
    }
    if (state.status === 'failed') {
      // 这条音源对不上歌词，把候选还回去让人换一条
      bubble.pickState = bubble.candidates.length ? 'ready' : 'empty'
      bubble.text = (state.reason || `《${bubble.keyword}》没转成`) + ' 换一条试试'
      return
    }
  }
  bubble.pickState = 'empty'
  bubble.text = '转太久了 先不转了 待会儿再试'
}

async function refreshState() {
  try {
    const res = await fetch('/api/state')
    if (!res.ok) throw new Error('state ' + res.status)
    const data = await res.json()
    state.online = !!data.online
    state.model = data.model || ''
    state.messageCount = data.messageCount || 0
    applyProfile(data.profile || {})
  } catch (e) {
    state.online = false
  }
}

function applyProfile(data) {
  profile.nickname = data.nickname || ''
  profile.tone = data.tone || '温和、自然'
  profile.relationship = data.relationship || '朋友'
  profile.interestsText = (data.interests || []).join('，')
  profile.avoidText = (data.avoid || []).join('，')
  profile.notes = data.notes || ''
}

async function loadHistory() {
  try {
    const res = await fetch('/api/history')
    if (!res.ok) return
    const data = await res.json()
    messages.value = (data.messages || []).flatMap((item) => {
      // 括号里的是系统帮我记的事件（唱了歌之类），不往聊天记录里显示
      if ((item.content || '').trim().startsWith('（')) {
        return []
      }
      if (item.role !== 'assistant') {
        return [{ role: item.role, text: item.content }]
      }
      // 伴侣一条回复里可能有多行，按行还原成多个气泡
      return (item.content || '')
        .split('\n')
        .flatMap((line) => splitIntoBubbles(line))
        .filter(Boolean)
        .map((line) => ({ role: 'assistant', text: line }))
    })
    scrollBottom()
  } catch (e) {
    // 历史记录读取失败不影响新对话
  }
}

function splitTags(text) {
  return text
    .split(/[,，、;；]/)
    .map((item) => item.trim())
    .filter(Boolean)
}

async function saveProfile() {
  savingProfile.value = true
  profileStatus.value = ''
  try {
    const res = await fetch('/api/profile', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        nickname: profile.nickname,
        tone: profile.tone,
        relationship: profile.relationship,
        interests: splitTags(profile.interestsText),
        avoid: splitTags(profile.avoidText),
        notes: profile.notes,
      }),
    })
    if (!res.ok) throw new Error('保存失败')
    const data = await res.json()
    applyProfile(data.profile || {})
    profileStatus.value = '已保存'
    setTimeout(() => {
      profileStatus.value = ''
    }, 2000)
  } catch (e) {
    profileStatus.value = '保存失败，请重试'
  } finally {
    savingProfile.value = false
  }
}

async function clearHistory() {
  try {
    await fetch('/api/history', { method: 'DELETE' })
  } finally {
    messages.value = []
    drawerOpen.value = false
  }
}

function scrollBottom() {
  nextTick(() => {
    if (chatEl.value) {
      chatEl.value.scrollTop = chatEl.value.scrollHeight
    }
  })
}

function autoGrow(event) {
  const el = event.target
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 160) + 'px'
}

// 底下这排小脸，手动给她换个表情，几秒后自己收回
const emotionButtons = [
  { key: 'wave', icon: '👋', label: '挥手' },
  { key: 'happy', icon: '😊', label: '开心' },
  { key: 'shy', icon: '😳', label: '害羞' },
  { key: 'tired', icon: '😴', label: '困了' },
  { key: 'angry', icon: '😠', label: '生气' },
]
let emotionTimer = null
// 她会低头欠身，但手臂抬不起来，挥手这块用旁边飘的小手补上
const waving = ref(false)
let waveTimer = null

function pressEmotion(key) {
  if (!stageRef.value) return
  // 挥手是一次性动作，不占表情位
  if (key === 'wave') {
    stageRef.value.wave()
    waving.value = true
    if (waveTimer) clearTimeout(waveTimer)
    waveTimer = setTimeout(() => {
      waving.value = false
    }, 1800)
    return
  }
  stageRef.value.setEmotion(key)
  if (emotionTimer) clearTimeout(emotionTimer)
  emotionTimer = setTimeout(() => {
    if (stageRef.value) stageRef.value.resetExpression()
  }, 2800)
}

// 摸头：当成一句话发过去，让她顺着接一句，别连着摸刷屏
let patAt = 0
function onPat() {
  // 点她一下就说明想说话，输入条直接放出来；两分钟不搭理才自己收回去
  if (petMode) petSayShow()
  if (Date.now() - patAt < 8000) return
  patAt = Date.now()
  send('（我伸手摸了摸你的头）')
}

// 番茄钟到点、待办到点，都从这走：界面上出一条她的消息，顺手念出来
function sayBySelf(text) {
  const bubble = reactive({ role: 'assistant', text })
  messages.value.push(bubble)
  scrollBottom()
  voiceMessages([bubble])
}

let dueTimer = null

async function checkDue() {
  try {
    const res = await fetch('/api/tools/due')
    if (!res.ok) return
    const list = await res.json()
    if (!Array.isArray(list) || !list.length) return
    // 同一时刻可能有好几件到点，合成一句话说
    // 一条一条发的话，气泡只会留下最后一条，前面那条就看不见了
    const names = list.map((item) => '「' + item.text + '」').join(' 还有 ')
    if (list.length === 1) {
      sayBySelf('提醒你 该' + names + '了')
    } else {
      sayBySelf('提醒你 ' + list.length + ' 件事 ' + names + ' 都到点了')
    }
    await fetch('/api/tools/due/ack', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ids: list.map((item) => item.id) }),
    })
  } catch (e) {
    // 后端没起来就等下一轮
  }
}

async function send(preset) {
  // 摸头这类互动也从这儿发，preset 传一段固定文字，输入框就不用管
  const text = (typeof preset === 'string' ? preset : input.value).trim()
  if (!text || sending.value) return

  if (typeof preset !== 'string') input.value = ''
  sending.value = true
  stopSpeaking()
  // 点发送时的这一下顺手把音频上下文解锁，后面拼唱腔才播得出声
  getAudioCtx()
  messages.value.push({ role: 'user', text })

  // 点歌：语音关着也要唱，说清是哪首才走曲库/候选，光一句“唱的不错”交给模型接话
  if (/唱|来/.test(text)) {
    const keyword = songRequest(text)
    const picked = keyword ? findSong(keyword) : null
    if (picked) {
      // 整首歌三四分钟，别把输入框锁死，后台播完就行
      playLibrarySong(picked, wantsFullSong(text)).catch(() => {})
      sending.value = false
      scrollBottom()
      return
    }
    if (keyword) {
      openSongPicker(keyword, wantsFullSong(text))
      sending.value = false
      scrollBottom()
      return
    }
    // 说了要唱但没点名：从曲库里随机挑一首真带伴奏的，别让模型现编歌词
    if (singIntent(text) && songs.value.length) {
      const pool = songs.value.filter((song) => song.name !== songs.value[songs.value.length - 1].name)
      const list = pool.length ? pool : songs.value
      playLibrarySong(list[Math.floor(Math.random() * list.length)], wantsFullSong(text)).catch(() => {})
      sending.value = false
      scrollBottom()
      return
    }
  }

  const ctx = { bubbles: [], buffer: '', startNew: false, from: messages.value.length, sing: false, singSeed: null, sticker: '' }
  newBubble(ctx)
  scrollBottom()

  try {
    const res = await fetch('/api/chat', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ message: text, sessionId: 'default' }),
    })
    if (!res.ok) {
      throw new Error(res.status === 400 ? '消息不能为空' : `请求失败（${res.status}）`)
    }
    await readStream(res, ctx)
  } catch (e) {
    failAssistant(ctx, '连接失败：' + e.message)
    state.online = false
  } finally {
    finishAssistant(ctx)
    sending.value = false
    scrollBottom()
  }
}

function newBubble(ctx) {
  const bubble = reactive({ role: 'assistant', text: '', pending: true, error: false, sing: !!ctx.sing, singSeed: ctx.singSeed })
  messages.value.push(bubble)
  ctx.bubbles.push(bubble)
  ctx.startNew = false
  return bubble
}

function currentBubble(ctx) {
  if (ctx.startNew) {
    return newBubble(ctx)
  }
  return ctx.bubbles[ctx.bubbles.length - 1]
}

// 流式文本按换行拆成多条独立气泡，像微信里连发几条
function feedDelta(ctx, text) {
  ctx.buffer += text
  // 真正开始回答了，把“前面还有几个人”那句占位清掉
  ctx.bubbles.forEach((bubble) => {
    if (bubble.queued) {
      bubble.queued = false
      bubble.text = ''
    }
  })
  // 唱的那轮，气泡可能在收到标记之前就建好了，这里统一补上
  if (ctx.sing) {
    ctx.bubbles.forEach((bubble) => {
      bubble.sing = true
      bubble.singSeed = ctx.singSeed
    })
  }
  let index
  while ((index = ctx.buffer.indexOf('\n')) >= 0) {
    const line = ctx.buffer.slice(0, index).replace(/[。；]+$/, '')
    ctx.buffer = ctx.buffer.slice(index + 1)
    if (!line) continue
    if (ctx.startNew && ctx.bubbles.length >= 5) {
      const last = ctx.bubbles[ctx.bubbles.length - 1]
      last.text = cleanLive((last.text + ' ' + line).trim())
      last.pending = false
    } else {
      const bubble = currentBubble(ctx)
      bubble.text = cleanLive(line)
      bubble.pending = false
      ctx.startNew = true
      // 唱的一轮要整首拼成一条，这里先不合成
      if (!bubble.sing) {
        prepareVoice(bubble)
      }
    }
  }

  const rest = cleanLive(ctx.buffer.trim())
  if (rest) {
    if (ctx.startNew && ctx.bubbles.length >= 5) {
      const last = ctx.bubbles[ctx.bubbles.length - 1]
      last.text = cleanLive((last.text + ' ' + rest).trim())
      last.pending = false
    } else {
      const bubble = currentBubble(ctx)
      bubble.text = rest
      bubble.pending = false
    }
  }
  scrollBottom()
}

function failAssistant(ctx, message) {
  const bubble = ctx.bubbles[ctx.bubbles.length - 1] || newBubble(ctx)
  bubble.pending = false
  bubble.error = true
  bubble.text = bubble.text || message
}

function finishAssistant(ctx) {
  ctx.bubbles.forEach((bubble) => {
    bubble.pending = false
  })
  if (!ctx.bubbles.some((bubble) => bubble.text || bubble.error)) {
    const bubble = ctx.bubbles[ctx.bubbles.length - 1] || newBubble(ctx)
    bubble.text = '……'
    bubble.pending = false
  }
  // 模型爱把“哈？”“嗯…”单独甩一条当开场敷衍，后面还有正经话就把这条扔掉
  const fillers = ['哈？', '哈?', '嗯', '嗯…', '嗯...', '啊？', '啊?', '哦', '哦？', '呃', '诶？']
  const turn = messages.value
    .slice(ctx.from)
    .filter((item) => item.role === 'assistant' && item.text)
  if (turn.length >= 2 && fillers.includes(turn[0].text.trim())) {
    const drop = turn[0]
    messages.value = messages.value.filter((item) => item !== drop)
    ctx.bubbles = ctx.bubbles.filter((item) => item !== drop)
  }
  // 长句整段没换行的那种，也把“（配图：xx）”摘掉
  ctx.bubbles.forEach((bubble) => {
    if (bubble.text) {
      bubble.text = stripCaption(bubble.text)
    }
  })
  // 模型没换行时，把长句按标点拆成几条，保证像连发消息
  explodeLongBubbles(ctx)
  // 清掉流式过程中留下的空气泡（表情图气泡没文字，别误删）
  messages.value = messages.value.filter((item) => item.role !== 'assistant' || item.text || item.error || item.sticker)
  const bubbles = messages.value
    .slice(ctx.from)
    .filter((item) => item.role === 'assistant' && item.text)
  if (ctx.sing && bubbles.length) {
    // 唱的一轮把几行词并成一条语音消息，不然一句一个语音条，听着也断
    const lyrics = bubbles.map((bubble) => bubble.text).join(' ')
    messages.value = messages.value.filter((item, index) => index < ctx.from || item.role !== 'assistant')
    const song = reactive({
      role: 'assistant',
      text: lyrics,
      sing: true,
      singSeed: ctx.singSeed,
      pending: false,
    })
    messages.value.push(song)
    // 唱歌不受语音开关影响，关着也要出声
    voiceMessages([song], true)
    return
  }
  // 开启语音时，回复直接变成语音消息，不再是文字气泡
  voiceMessages(bubbles)
  // 这轮配了表情图，等话说完了再贴一张
  if (ctx.sticker) {
    messages.value.push(reactive({ role: 'assistant', sticker: ctx.sticker, text: '' }))
    // 顺手让舞台上的形象换成对应表情
    stageEmotion(ctx.sticker)
    scrollBottom()
  }
}

function explodeLongBubbles(ctx) {
  const next = []
  for (const message of messages.value) {
    if (!ctx.bubbles.includes(message)) {
      next.push(message)
      continue
    }
    const parts = splitIntoBubbles(message.text)
    if (parts.length <= 1) {
      message.text = parts[0] || message.text
      next.push(message)
      continue
    }
    parts.forEach((part, index) => {
      if (index === 0) {
        resetVoice(message)
        message.text = part
        next.push(message)
      } else {
        next.push(reactive({ role: 'assistant', text: part, error: message.error, sing: message.sing, singSeed: message.singSeed }))
      }
    })
  }
  messages.value = next
}

// 气泡被拆开或改写后，原来那段音频就对不上了，直接丢掉重合成
function resetVoice(bubble) {
  if (bubble.audioUrl) {
    URL.revokeObjectURL(bubble.audioUrl)
  }
  if (bubble.singJobs) {
    bubble.singJobs.forEach((job) => {
      if (job.url) URL.revokeObjectURL(job.url)
    })
  }
  bubble.singJobs = null
  bubble.audioUrl = ''
  bubble.audioPromise = null
  bubble.audioState = ''
  bubble.duration = 0
  bubble.playing = false
}

// 模型爱自己编“（配图：挑眉.jpg）”这种说明，图其实是系统另挑的，留着只会对不上
function stripCaption(text) {
  return (text || '')
    .replace(/[（(]\s*配图\s*[：:][^）)]*[）)]/g, '')
    .replace(/[（(]\s*[图圖]\s*[：:][^）)]*[）)]/g, '')
    .trim()
}

// 屏幕上也要边收边清：模型爱写括号旁白、波浪号，偶尔还会陷进复读
// 后端只在收尾时清一次，流式推过来的原文得在这儿挡一道
// 只留人脸表情，咖啡杯、星星、火箭、手势这些一律删掉，8B 爱一个词配一串图
function keepFaceEmoji(text) {
  const FACE = /[\u{1F600}-\u{1F64F}\u{1F910}-\u{1F92F}\u263A\u2639\u263B]/u
  const OTHER = /[\u{1F000}-\u{1F2FF}\u{1F300}-\u{1F5FF}\u{1F650}-\u{1F6FF}\u{1F900}-\u{1F9FF}\u{1FA00}-\u{1FAFF}\u2600-\u27BF\u2B00-\u2BFF\uFE0F\u200D\u20E3]/u
  let out = ''
  for (const ch of text || '') {
    if (FACE.test(ch)) out += ch
    else if (OTHER.test(ch)) continue
    else out += ch
  }
  return out
}

function cleanLive(text) {
  let out = stripCaption(text || '')
  // 括号旁白整段抹掉，剩下的半个括号也一起清
  out = out.replace(/[（(][^（）()]{1,20}[）)]/g, '').replace(/[（）()]/g, '').replace(/[～~]/g, '')
  out = keepFaceEmoji(out).replace(/[ \t]{2,}/g, ' ')
  // 同一块连着重三遍：只留一遍
  for (let i = 0; i < 2; i++) {
    out = out.replace(/(.{4,60}?)\1{2,}/g, '$1')
  }
  // 六个字在九十来个字里出现三次，就是卡住了，从第一次说完的地方截断
  for (let i = 0; i + 6 <= out.length; i++) {
    const gram = out.slice(i, i + 6)
    const second = out.indexOf(gram, i + 1)
    if (second < 0) continue
    const third = out.indexOf(gram, second + 1)
    if (third < 0 || third + 6 - i > 90) continue
    out = out.slice(0, i + 6)
    break
  }
  return out.trim()
}

function splitIntoBubbles(text) {
  const tidy = (value) => (value || '').replace(/[～~]/g, '').replace(/[。；]+$/g, '').trim()
  const trimmed = tidy(text)
  if (!trimmed || trimmed.length <= 28) return [trimmed]

  // 只按句末标点切，且不切断引号内的内容，避免把一句台词拆成两半
  const sentences = []
  let current = ''
  let depth = 0
  const openQuotes = ['“', '「', '『', '"']
  const closeQuotes = ['”', '」', '』', '"']
  for (const char of trimmed) {
    current += char
    if (openQuotes.includes(char)) depth++
    if (closeQuotes.includes(char) && depth > 0) depth--
    if (depth === 0 && '。！？!?…'.includes(char)) {
      sentences.push(current.trim())
      current = ''
    }
  }
  if (current.trim()) sentences.push(current.trim())
  if (sentences.length <= 1) return [trimmed]

  const groups = []
  let group = ''
  for (const sentence of sentences) {
    if (group && (group.length + sentence.length) > 25 && groups.length < 2) {
      groups.push(group)
      group = sentence
    } else {
      group += sentence
    }
  }
  if (group) groups.push(group)
  return groups.slice(0, 3).map(tidy)
}

async function readStream(res, ctx) {
  const reader = res.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })

    let index
    while ((index = buffer.indexOf('\n\n')) >= 0) {
      handleEvent(buffer.slice(0, index), ctx)
      buffer = buffer.slice(index + 2)
    }
  }
}

function handleEvent(chunk, ctx) {
  for (const line of chunk.split('\n')) {
    if (!line.startsWith('data:')) continue
    const raw = line.slice(5).trim()
    if (!raw) continue
    let payload
    try {
      payload = JSON.parse(raw)
    } catch (e) {
      continue
    }
    if (payload.type === 'delta') {
      feedDelta(ctx, payload.text)
    } else if (payload.type === 'meta') {
      // 后端开流前就知道这轮在不在唱
      ctx.sing = !!payload.sing
      ctx.sticker = payload.sticker || ''
    } else if (payload.type === 'queued') {
      // 同一会话里还有人在问，排着队呢
      const bubble = ctx.bubbles[ctx.bubbles.length - 1]
      if (bubble && !bubble.text) {
        bubble.text = `前面还有 ${payload.position} 个人在问 稍等`
        bubble.queued = true
      }
    } else if (payload.type === 'done') {
      // 表情图是回复生成完才挑的，按这轮的情绪选，贴得住
      if (payload.sticker) {
        ctx.sticker = payload.sticker
      }
    } else if (payload.type === 'error') {
      failAssistant(ctx, payload.message || '出错了')
    }
  }
}
</script>

<template>
  <!-- 桌宠模式：整屏透明窗，只有她站在桌面上，双击穿到聊天窗 -->
  <div v-if="petMode" class="pet-root">
    <VideoStage
      ref="stageRef"
      class="stage-bg"
      @pat="onPat"
      @move="onStageMove"
      @open="openChatWindow"
      @dblclick="openChatWindow"
    />
    <div
      v-if="petBubble"
      class="pet-bubble"
      :class="{ flip: petFlip }"
      :style="{
        left: 'calc(50% + ' + (petOffset.x + (petFlip ? -76 : 76)) + 'px)',
        bottom: 'calc(min(22vh, 200px) - 56px - ' + petOffset.y + 'px)',
      }"
    ><span class="pet-bubble-text">{{ petBubble }}</span><span class="pet-bubble-tail"></span></div>

    <!-- 直接跟她说话：平时很淡，鼠标移上去才亮起来。位置跟着她走 -->
    <div
      ref="petSayRef"
      class="pet-say"
      :class="{ on: petSayVisible }"
      :style="{
        left: 'clamp(132px, calc(50% + ' + petOffset.x + 'px), calc(100% - 132px))',
        bottom: 'calc(min(22vh, 200px) + 10px - ' + petOffset.y + 'px)',
      }"
      @pointerenter="petSayTouch"
    >
      <input
        v-model="petInput"
        class="pet-say-input"
        placeholder="跟她说点什么"
        @input="petSayTouch"
        @pointerdown="petFocus(true)"
        @focus="petFocus(true)"
        @blur="petFocus(false)"
        @keyup.enter="sendPetInput"
        @keyup.esc="petInput = ''"
      />
      <button v-if="petInput.trim()" class="pet-say-go" @click="sendPetInput">发</button>
    </div>
  </div>

  <div v-else class="app">
    <!-- 背景皮肤：深色玻璃打底，细网格加两团慢慢飘的光晕 -->
    <div class="bg-skin" aria-hidden="true">
      <video class="bg-photo" src="/bg.mp4" autoplay muted loop playsinline></video>
      <span class="bg-veil"></span>
    </div>

    <header class="topbar glass">
      <div class="brand">
        <span class="brand-dot" :class="{ off: !state.online }"></span>
        <div>
          <h1>大肥鱼</h1>
          <p class="sub" :class="{ offline: !state.online }">
            {{ state.online ? '在线 · ' + state.model : '未连接 Ollama' }}
          </p>
        </div>
      </div>
      <div class="topbar-actions">
        <button class="icon-btn" :class="{ on: voiceOn }" @click="toggleVoice">
          {{ voiceOn ? '语音开' : '语音关' }}
        </button>
        <button class="icon-btn" :class="{ on: toolsOpen }" @click="toolsOpen = !toolsOpen">待办</button>
        <button class="icon-btn" @click="drawerOpen = true">设置</button>
      </div>
    </header>

    <main ref="chatEl" class="chat">
      <div v-if="!messages.length" class="empty-tip">
        <p>在下面随便说点什么吧，TA 会像熟人一样回你。</p>
      </div>
      <div
        v-for="(message, index) in messages"
        :key="index"
        class="msg"
        :class="[message.role, { pending: message.pending, error: message.error, photo: message.sticker }]"
      >
        <div class="avatar">{{ message.role === 'user' ? '我' : '伴' }}</div>
        <div class="content">
          <div v-if="message.sticker" class="sticker-wrap">
            <img class="sticker" :src="'/stickers/' + message.sticker" alt="表情" />
          </div>
          <div v-else-if="message.songPick" class="song-pick">
            <p class="song-text">{{ message.text }}</p>
            <div v-if="message.pickState === 'searching'" class="song-step">找音源中…</div>
            <template v-else-if="message.pickState === 'ready'">
              <button
                v-for="item in message.candidates"
                :key="item.id"
                class="song-option"
                @click="chooseSong(message, item)"
              >
                <span class="song-name">{{ item.name }}</span>
                <span class="song-meta">
                  {{ item.artist }} · {{ fmtSeconds(item.seconds) }} ·
                  {{ item.fee === 1 ? '只有试听' : '能整首' }}{{ item.source === 'kuwo' ? ' · 酷我' : '' }}
                </span>
              </button>
            </template>
            <div v-else-if="message.pickState === 'building'" class="song-step">
              {{ message.chosen }} · {{ message.step }} · 大概三四分钟
            </div>
          </div>
          <div
            v-else-if="message.audioUrl && !message.showText"
            class="voice"
            :class="{ playing: message.playing }"
            @click="togglePlay(message)"
          >
            <span class="voice-icon">{{ message.playing ? '❙❙' : '▶' }}</span>
            <span class="wave" aria-hidden="true"><i></i><i></i><i></i><i></i><i></i></span>
            <span class="voice-len">{{ message.duration || 0 }}″</span>
            <span v-if="message.songName" class="voice-song">《{{ message.songName }}》</span>
            <span class="voice-to-text" @click.stop="message.showText = true">文字</span>
          </div>
          <template v-else>
            <span>{{ message.text }}</span>
            <span
              v-if="message.audioUrl"
              class="voice-to-text inline"
              @click.stop="message.showText = false"
            >语音</span>
            <span v-else-if="message.audioState === 'loading'" class="voice-loading">语音生成中</span>
          </template>
        </div>
      </div>
    </main>

    <div class="emotion-bar">
      <button
        v-for="item in emotionButtons"
        :key="item.key"
        class="emotion-btn"
        :title="item.label"
        @click="pressEmotion(item.key)"
      >{{ item.icon }}</button>
    </div>

    <footer class="composer">
      <textarea
        v-model="input"
        rows="1"
        placeholder="说点什么…"
        @keydown.enter.exact.prevent="send()"
        @input="autoGrow"
      ></textarea>
      <button class="send-btn" :disabled="sending || !input.trim()" @click="send()">
        {{ sending ? '回复中' : '发送' }}
      </button>
    </footer>

    <div v-if="toolsOpen" class="tools-shell">
      <div class="tools-backdrop" @click="toolsOpen = false"></div>
      <div class="tools-card">
        <div class="tools-card-head">
          <span>实用工具</span>
          <button class="icon-btn" @click="toolsOpen = false">关闭</button>
        </div>
        <ToolsPanel @remind="sayBySelf" />
      </div>
    </div>

    <div v-if="drawerOpen" class="drawer">
      <div class="drawer-backdrop" @click="drawerOpen = false"></div>
      <aside class="drawer-panel">
        <div class="drawer-head">
          <h2>设置</h2>
          <button class="icon-btn" @click="drawerOpen = false">关闭</button>
        </div>

        <section class="section">
          <div class="section-head">
            <h3>用户画像</h3>
            <span v-if="profileStatus" class="status">{{ profileStatus }}</span>
          </div>
          <p class="hint">这些内容会写进系统提示词，影响 TA 对你的称呼和说话方式。</p>
          <label>
            你的称呼
            <input v-model="profile.nickname" placeholder="比如：小凯" />
          </label>
          <label>
            期望语气
            <input v-model="profile.tone" placeholder="温和、自然" />
          </label>
          <label>
            关系
            <input v-model="profile.relationship" placeholder="朋友 / 恋人 / 搭档" />
          </label>
          <label>
            兴趣
            <input v-model="profile.interestsText" placeholder="用逗号分隔，比如：看番，写代码" />
          </label>
          <label>
            忌讳
            <input v-model="profile.avoidText" placeholder="用逗号分隔" />
          </label>
          <label>
            备注
            <textarea v-model="profile.notes" placeholder="还有什么想让它记住的"></textarea>
          </label>
          <button class="primary-btn" :disabled="savingProfile" @click="saveProfile">
            {{ savingProfile ? '保存中…' : '保存画像' }}
          </button>
        </section>

        <section class="section">
          <div class="section-head">
            <h3>对话</h3>
          </div>
          <p class="hint">对话记录暂存在后端内存中，重启服务后会清空。</p>
          <button class="icon-btn" @click="clearHistory">清空对话</button>
        </section>
      </aside>
    </div>
  </div>
</template>
