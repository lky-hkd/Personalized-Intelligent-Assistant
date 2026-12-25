<script setup>
import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import * as PIXI from 'pixi.js'
import { Live2DModel } from 'pixi-live2d-display/cubism4'

// 让库直接挂到全局，省得再配一层
window.PIXI = PIXI

const MODEL_URL = '/live2d/hiyori/Hiyori.model3.json'
// 动作组名换成新模型的，跟 model3.json 里一致
const IDLE_GROUP = 'Idle'
const TAP_GROUP = 'TapBody'

const emit = defineEmits(['pat'])
const host = ref(null)
const ready = ref(false)
const failed = ref('')
const model = shallowRef(null)
let app = null
let resizeObserver = null
let idleTimer = null
let speaking = false
let pokeUntil = 0

// 情绪 → 要叠哪几个参数。模型没有现成表情文件，就直接改参数，比加载 exp3 稳
const FACES = {
  happy: { ParamEyeLSmile: 1, ParamEyeRSmile: 1, ParamEyeLOpen: -0.2, ParamEyeROpen: -0.2, ParamMouthForm: 1, ParamCheek: 0.3, ParamBrowLForm: 0.5, ParamBrowRForm: 0.5 },
  sad: { ParamBrowLY: 0.25, ParamBrowRY: 0.25, ParamBrowLAngle: 0.5, ParamBrowRAngle: 0.5, ParamBrowLForm: -0.7, ParamBrowRForm: -0.7, ParamMouthForm: -1, ParamEyeLOpen: -0.25, ParamEyeROpen: -0.25 },
  angry: { ParamBrowLX: 0.35, ParamBrowRX: 0.35, ParamBrowLAngle: -0.5, ParamBrowRAngle: -0.5, ParamBrowLY: -0.2, ParamBrowRY: -0.2, ParamBrowLForm: -0.8, ParamBrowRForm: -0.8, ParamMouthForm: -0.8 },
  shy: { ParamCheek: 1, ParamEyeLOpen: -0.35, ParamEyeROpen: -0.35, ParamEyeLSmile: 0.4, ParamEyeRSmile: 0.4, ParamBrowLForm: -0.5, ParamBrowRForm: -0.5, ParamBrowLY: -0.15, ParamBrowRY: -0.15, ParamMouthForm: -0.4, ParamEyeBallX: 0.4, ParamEyeBallY: -0.4 },
  tired: { ParamEyeLOpen: -0.65, ParamEyeROpen: -0.65, ParamBrowLY: -0.2, ParamBrowRY: -0.2, ParamMouthForm: -0.3, ParamMouthOpenY: 0.25 },
  speechless: { ParamEyeLOpen: -0.95, ParamEyeROpen: -0.95, ParamBrowLForm: 0.6, ParamBrowRForm: 0.6, ParamBrowLY: 0.15, ParamBrowRY: 0.15, ParamMouthForm: -0.7 },
  surprise: { ParamEyeLOpen: 0.4, ParamEyeROpen: 0.4, ParamBrowLY: 0.4, ParamBrowRY: 0.4, ParamBrowLAngle: 0.3, ParamBrowRAngle: 0.3, ParamMouthOpenY: 0.45, ParamMouthForm: -0.2 },
}

// 正在演的情绪和它的强度，强度用来做淡入淡出，不硬切
let faceKey = ''
let faceWeight = 0

// 没说话的时候偶尔左右张望一下，别一直盯着一个点
let lookX = 0
let lookTarget = 0
let lookTimer = 0

function applyIdleLook(dt) {
  const m = model.value
  if (!m) return
  lookTimer -= dt
  if (lookTimer <= 0) {
    // 说话时看着对方，不说话才东张西望
    lookTimer = 2.5 + Math.random() * 4
    lookTarget = speaking ? 0 : (Math.random() - 0.5) * 26
  }
  lookX += (lookTarget - lookX) * Math.min(1, dt * 2.2)
  const core = m.internalModel.coreModel
  addParam(core, 'ParamAngleX', lookX)
  addParam(core, 'ParamAngleZ', lookX * 0.25)
}

function fitModel() {
  if (!app || !model.value) return
  const { width, height } = app.screen
  const m = model.value
  const im = m.internalModel
  // 用内部模型的固定尺寸算，不要用 model.width（它跟着当前缩放走，算出来会越放越大）
  const baseW = (im && im.width) || im.originalWidth || 1
  const baseH = (im && im.height) || im.originalHeight || 1
  let scale = Math.min(width / baseW, height / baseH)
  if (!Number.isFinite(scale) || scale <= 0) {
    scale = 1
  }
  // 立绘站在画面下沿：锚点放到底部中心
  m.anchor.set(0.5, 1)
  m.scale.set(scale)
  m.x = width / 2
  m.y = height
}

// 说话时按时间起伏张嘴，停下就闭上；写在动作更新之后才不会被盖掉
let mouthPhase = 0
function applyMouth(dt) {
  const m = model.value
  if (!m) return
  let value = 0
  if (speaking) {
    mouthPhase += dt * 11
    value = 0.12 + Math.abs(Math.sin(mouthPhase)) * 0.55 + Math.random() * 0.15
  }
  try {
    m.internalModel.coreModel.setParameterValueById('ParamMouthOpenY', value)
  } catch (e) {
    // 模型没这个参数就算了
  }
}

// 往参数的当前值上叠一点，动作文件里的值不会被硬盖掉
function addParam(core, id, delta) {
  if (!delta) return
  try {
    core.setParameterValueById(id, core.getParameterValueById(id) + delta)
  } catch (e) {
    // 参数不存在就跳过
  }
}

// 打招呼：官方样例模型的手臂是贴身贴图，抬不起来，只能低头欠身笑一下，手由页面上的小图标代替
const BOW_LEN = 1.5
let bowT = -1

function wave() {
  bowT = 0
  faceKey = 'happy'
}

// 参数往哪边推空间大就往哪边推，不同模型的正负方向不一样
function paramDir(core, id) {
  try {
    const index = core.getParameterIndex(id)
    const max = core.getParameterMaximumValue(index)
    const min = core.getParameterMinimumValue(index)
    const def = core.getParameterDefaultValue(index)
    return Math.abs(max - def) >= Math.abs(def - min) ? 1 : -1
  } catch (e) {
    return 1
  }
}

function applyBow(dt) {
  if (bowT < 0) return
  const m = model.value
  if (!m) return
  bowT += dt
  if (bowT >= BOW_LEN) {
    bowT = -1
    if (faceKey === 'happy') faceKey = ''
    return
  }
  // 0 → 1 → 0，低头再抬起来
  const curve = Math.sin((bowT / BOW_LEN) * Math.PI)
  const core = m.internalModel.coreModel
  addParam(core, 'ParamAngleY', 18 * paramDir(core, 'ParamAngleY') * curve)
  // 再歪个头，比单纯的点头更好认
  addParam(core, 'ParamAngleZ', 14 * paramDir(core, 'ParamAngleZ') * curve)
  addParam(core, 'ParamBodyAngleX', 3 * paramDir(core, 'ParamBodyAngleX') * curve)
  addParam(core, 'ParamBodyAngleZ', 3 * paramDir(core, 'ParamBodyAngleZ') * curve)
}

// 情绪参数在动作之后叠加，强度平滑过渡
function applyFace(dt) {
  const m = model.value
  if (!m) return
  const target = faceKey ? 1 : 0
  faceWeight += (target - faceWeight) * Math.min(1, dt * 8)
  if (!faceKey && faceWeight < 0.01) {
    faceWeight = 0
    return
  }
  const face = FACES[faceKey]
  if (!face) return
  const core = m.internalModel.coreModel
  for (const id in face) {
    addParam(core, id, face[id] * faceWeight)
  }
}

// ---- 小动作与互动 ----

function playIdle(m) {
  const mm = m.internalModel && m.internalModel.motionManager
  if (!mm) return
  try {
    mm.startRandomMotion(IDLE_GROUP, 1)
  } catch (e) {
    // 模型没有待机动作就算了
  }
}

// 每过几秒确认一下动作播完了，播完就换下一个，人物不会僵在原地
function keepIdle(m) {
  if (idleTimer) clearInterval(idleTimer)
  idleTimer = setInterval(() => {
    const mm = m.internalModel && m.internalModel.motionManager
    if (!mm) return
    try {
      if (mm.isFinished()) {
        // 大部分时候换待机动作，偶尔抽一个被戳的动作，看着像自己动了一下
        mm.startRandomMotion(Math.random() > 0.8 ? TAP_GROUP : IDLE_GROUP, 1)
      }
    } catch (e) {
      // 忽略
    }
  }, 4000)
}

// 鼠标位置换算成画布坐标，交给模型做注视
function followPointer(event) {
  if (!app || !model.value || dragging || Date.now() < pokeUntil) return
  const view = app.view
  if (!view) return
  const rect = view.getBoundingClientRect()
  const x = event.clientX - rect.left
  const y = event.clientY - rect.top
  if (x < -80 || y < -80 || x > rect.width + 80 || y > rect.height + 80) return
  try {
    model.value.focus(x, y)
  } catch (e) {
    // 忽略
  }
}

// 按一下就往哪儿拎：拖走就是拖动，原地松手才算戳一下
let dragging = false
let dragMoved = false
let dragStart = { x: 0, y: 0, mx: 0, my: 0 }

function startDrag(event) {
  const m = model.value
  if (!m || !app) return
  dragging = true
  dragMoved = false
  dragStart = { x: event.clientX, y: event.clientY, mx: m.x, my: m.y }
  window.addEventListener('pointermove', onDragMove)
  window.addEventListener('pointerup', onDragEnd)
}

function onDragMove(event) {
  const m = model.value
  if (!dragging || !m || !app) return
  const dx = event.clientX - dragStart.x
  const dy = event.clientY - dragStart.y
  if (!dragMoved && Math.hypot(dx, dy) > 6) {
    dragMoved = true
  }
  if (!dragMoved) return
  // 别让她被拖出画面
  const { width, height } = app.screen
  m.x = Math.min(Math.max(dragStart.mx + dx, width * 0.12), width * 0.88)
  m.y = Math.min(Math.max(dragStart.my + dy, height * 0.45), height * 1.02)
}

function onDragEnd(event) {
  window.removeEventListener('pointermove', onDragMove)
  window.removeEventListener('pointerup', onDragEnd)
  const moved = dragMoved
  dragging = false
  dragMoved = false
  if (!moved) poke(event)
}

// 戳一下：上半身是被摸头就害羞，其他地方就是普通反应
function poke(event) {
  const m = model.value
  if (!m || !app) return
  const rect = app.view.getBoundingClientRect()
  const y = event.clientY - rect.top
  const mm = m.internalModel && m.internalModel.motionManager
  pokeUntil = Date.now() + 1500
  // 头部大概占画面上三分之一，再往下就是身上，分开算
  const head = y < rect.height * 0.3
  try {
    if (mm) mm.startRandomMotion(TAP_GROUP, 3)
  } catch (e) {
    // 忽略
  }
  setEmotion(head ? 'shy' : 'happy')
  // 摸头交给上层去说一句话，光弹个表情太干
  if (head) emit('pat')
  setTimeout(() => {
    resetExpression()
    playIdle(m)
  }, 2200)
}

onMounted(async () => {
  try {
    app = new PIXI.Application({
      backgroundAlpha: 0,
      antialias: true,
      autoDensity: true,
      resolution: window.devicePixelRatio || 1,
      resizeTo: host.value,
      // 模型是挂在 PIXI.Ticker.shared 上更新的，不共用这个 ticker 就永远不刷新，画面全空
      sharedTicker: true,
    })
    host.value.appendChild(app.view)
    app.view.style.width = '100%'
    app.view.style.height = '100%'

    const loaded = await Live2DModel.from(MODEL_URL, {
      // 自己驱动更新：不依赖库内部的 Ticker 单例，pixi 被重复打包时也不会卡成白屏
      autoUpdate: false,
      idleMotionGroup: IDLE_GROUP,
    })
    model.value = loaded
    app.stage.addChild(loaded)
    fitModel()
    ready.value = true
    app.start()
    app.render()
    // 每帧自己推进模型：待机动作、眨眼、物理都靠这一句
    app.ticker.add(() => {
      if (!app || !model.value) return
      const dt = app.ticker && app.ticker.deltaMS ? app.ticker.deltaMS / 1000 : 1 / 60
      model.value.update(dt)
      // 口型、情绪这些写在动作更新之后，再重算一遍顶点，这一帧才看得到
      applyMouth(dt)
      applyFace(dt)
      applyIdleLook(dt)
      applyBow(dt)
      try {
        model.value.internalModel.coreModel.update()
      } catch (e) {
        // 换实现就不用这套，忽略
      }
    })
    // 待机动作不会自己起，手动起一个，播完再换下一个，人物才一直有小动作
    playIdle(loaded)
    keepIdle(loaded)
    // 一进来先挥个手打招呼
    setTimeout(() => wave(), 1200)
    // 鼠标在哪儿，头和眼神就跟着看哪儿
    window.addEventListener('pointermove', followPointer)
    // 点角色：拎得动，原地松手才算摸头/戳一下
    app.view.addEventListener('pointerdown', startDrag)

    resizeObserver = new ResizeObserver(() => fitModel())
    resizeObserver.observe(host.value)
  } catch (e) {
    failed.value = e && e.message ? e.message : '模型加载失败'
  }
})

onBeforeUnmount(() => {
  if (idleTimer) clearInterval(idleTimer)
  window.removeEventListener('pointermove', followPointer)
  if (app && app.view) app.view.removeEventListener('pointerdown', startDrag)
  window.removeEventListener('pointermove', onDragMove)
  window.removeEventListener('pointerup', onDragEnd)
  if (resizeObserver) resizeObserver.disconnect()
  if (app) app.destroy(true, { children: true })
})

// 说话时张嘴，停下就闭嘴
function setSpeaking(on) {
  speaking = !!on
}

// 按情绪换脸；认不出的情绪就回到默认脸
function setEmotion(emotion) {
  if (!FACES[emotion]) return
  faceKey = emotion
  // 换脸的同时给个小动作，不然只有表情变化会显得僵
  const mm = model.value && model.value.internalModel && model.value.internalModel.motionManager
  if (mm) {
    try {
      mm.startRandomMotion(TAP_GROUP, 2)
    } catch (e) {
      // 没这组动作就算了
    }
  }
}

function resetExpression() {
  faceKey = ''
}

defineExpose({ setSpeaking, setEmotion, resetExpression, wave, ready })
</script>

<template>
  <div class="stage-live2d">
    <div ref="host" class="stage-canvas"></div>
    <p v-if="failed" class="stage-failed">模型没加载出来：{{ failed }}</p>
  </div>
</template>
