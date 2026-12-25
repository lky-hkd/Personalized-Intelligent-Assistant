<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'

const emit = defineEmits(['pat'])

// 贴纸小人：一张透明贴纸 + 每帧算一点变换，比 Live2D 轻，动起来像吉祥物
const host = ref(null)
const imgEl = ref(null)
const faceEl = ref(null)
const mouthEl = ref(null)
const blinkOn = ref(false)
const ready = ref(false)
const failed = ref('')
const current = ref('')
// 情绪时在角色旁边弹一张小表情图，主体不换，省得换来换去跳大小
const moodImg = ref('')

const groups = ref({})
// 情绪前缀 → 贴纸分类，认不出的就笑一下
const GROUP_OF = {
  happy: 'happy',
  sad: 'sad',
  angry: 'angry',
  shy: 'shy',
  tired: 'tired',
  speechless: 'speechless',
  surprise: 'happy',
}

// 常驻脸：抠好的透明立绘
const DEFAULT_IMG = 'stand.png'

// 眼睛和嘴的位置，是按立绘像素量出来的
const EYES = [
  { left: 30.6, top: 37.5, width: 12.6, height: 5.6 },
  { left: 56.6, top: 37.5, width: 12.6, height: 5.6 },
]
const MOUTH = { left: 47.4, top: 45.6, width: 5.2, height: 4.2 }

function eyeStyle(eye) {
  return {
    left: eye.left + '%',
    top: eye.top + '%',
    width: eye.width + '%',
    height: eye.height + '%',
  }
}

const mouthStyle = {
  left: MOUTH.left + '%',
  top: MOUTH.top + '%',
  width: MOUTH.width + '%',
  height: MOUTH.height + '%',
}

let speaking = false
let breath = 0
let bob = 0
let tilt = 0
let tiltTarget = 0
let pop = 0
let offsetX = 0
let offsetY = 0
let raf = 0
let emotionTimer = null
let lookTimer = 0

function backToDefault() {
  if (DEFAULT_IMG) current.value = '/avatar/' + DEFAULT_IMG
}

// 情绪：身边弹一张同角色的小表情，主体只做个回应动作
function setEmotion(emotion) {
  const group = GROUP_OF[emotion]
  const list = groups.value[group]
  if (!list || !list.length) return
  moodImg.value = '/avatar/' + list[Math.floor(Math.random() * list.length)]
  pop = 0.7
  if (emotionTimer) clearTimeout(emotionTimer)
  emotionTimer = setTimeout(() => {
    moodImg.value = ''
  }, 3000)
}

function resetExpression() {
  moodImg.value = ''
}

// 说话时点得更快、身子跟着抖
function setSpeaking(on) {
  speaking = !!on
}

function wave() {
  pop = 1
  tiltTarget = 7
  setTimeout(() => {
    tiltTarget = 0
  }, 900)
}

// 每帧重算变换：呼吸、说话抖动、歪头、点击回弹，顺便带动嘴
let mouthPhase = 0

function loop() {
  raf = requestAnimationFrame(loop)
  const el = faceEl.value
  if (!el) return
  breath += 0.022
  bob += speaking ? 0.3 : 0.1
  const baseScale = 1 + Math.sin(breath) * 0.013
  const talkScale = speaking ? Math.sin(bob * 2) * 0.012 : 0
  const dy = Math.sin(breath * 0.9) * 4 + (speaking ? Math.sin(bob) * 4 : 0)
  tilt += (tiltTarget - tilt) * 0.07
  const popScale = pop > 0 ? Math.sin(pop * Math.PI) * 0.055 : 0
  if (pop > 0) pop = Math.max(0, pop - 0.07)
  el.style.transform =
    'translate(' + offsetX + 'px,' + (offsetY + dy) + 'px) rotate(' + tilt + 'deg) scale(' +
    (baseScale + talkScale + popScale) + ')'

  // 说话时嘴一开一合，不说就闭嘴
  const mouth = mouthEl.value
  if (mouth) {
    mouthPhase += speaking ? 0.5 : 0.12
    const open = speaking ? 0.35 + Math.abs(Math.sin(mouthPhase)) * 0.65 : 0
    mouth.style.opacity = open > 0.05 ? '1' : '0'
    mouth.style.transform =
      'scale(' + (0.8 + open * 0.2) + ',' + (0.2 + open * 0.85) + ')'
  }
}

// 隔几秒换个姿势张望一下
function idleLook() {
  lookTimer = window.setInterval(() => {
    if (speaking) return
    tiltTarget = (Math.random() - 0.5) * 12
    setTimeout(() => {
      tiltTarget = 0
    }, 1400 + Math.random() * 900)
  }, 3600)
}

// 眨眼：隔几秒眨一下，偶尔连眨两下
let blinkTimer = null
let blinkTimer2 = null

function blinkOnce() {
  blinkOn.value = true
  blinkTimer2 = setTimeout(() => {
    blinkOn.value = false
    if (Math.random() < 0.25) {
      blinkTimer2 = setTimeout(() => {
        blinkOn.value = true
        blinkTimer2 = setTimeout(() => {
          blinkOn.value = false
        }, 110)
      }, 170)
    }
  }, 130)
}

function scheduleBlink() {
  blinkTimer = setTimeout(() => {
    blinkOnce()
    scheduleBlink()
  }, 2200 + Math.random() * 4200)
}

// 点一下 = 戳一下（摸头交给上层说句话），拖 = 拎着她走
let dragging = false
let moved = false
let startX = 0
let startY = 0
let baseX = 0
let baseY = 0

function onPointerDown(event) {
  dragging = true
  moved = false
  startX = event.clientX
  startY = event.clientY
  baseX = offsetX
  baseY = offsetY
  if (imgEl.value) imgEl.value.style.cursor = 'grabbing'
  window.addEventListener('pointermove', onPointerMove)
  window.addEventListener('pointerup', onPointerUp)
}

function onPointerMove(event) {
  if (!dragging) return
  const dx = event.clientX - startX
  const dy = event.clientY - startY
  if (!moved && Math.hypot(dx, dy) > 6) moved = true
  if (!moved) return
  const limit = 240
  offsetX = Math.min(Math.max(baseX + dx, -limit), limit)
  offsetY = Math.min(Math.max(baseY + dy, -limit * 0.6), limit * 0.6)
}

function onPointerUp() {
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
  const wasDrag = moved
  dragging = false
  moved = false
  if (imgEl.value) imgEl.value.style.cursor = 'grab'
  if (wasDrag) return
  pop = 1
  emit('pat')
}

onMounted(async () => {
  try {
    const res = await fetch('/avatar/manifest.json')
    if (!res.ok) throw new Error('清单没找到')
    groups.value = await res.json()
    backToDefault()
    ready.value = true
    loop()
    idleLook()
    scheduleBlink()
  } catch (e) {
    failed.value = e && e.message ? e.message : '贴纸没加载出来'
  }
})

onBeforeUnmount(() => {
  if (raf) cancelAnimationFrame(raf)
  if (emotionTimer) clearTimeout(emotionTimer)
  if (lookTimer) clearInterval(lookTimer)
  if (blinkTimer) clearTimeout(blinkTimer)
  if (blinkTimer2) clearTimeout(blinkTimer2)
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
})

defineExpose({ setSpeaking, setEmotion, resetExpression, wave, ready })
</script>

<template>
  <div ref="host" class="stage-sticker">
    <div v-if="current" ref="faceEl" class="stage-face">
      <img
        ref="imgEl"
        class="stage-sticker-img"
        :src="current"
        alt=""
        draggable="false"
        @pointerdown="onPointerDown"
      />
      <span
        v-for="(eye, index) in EYES"
        :key="index"
        class="stage-eye"
        :class="{ on: blinkOn }"
        :style="eyeStyle(eye)"
      ></span>
      <span ref="mouthEl" class="stage-mouth" :style="mouthStyle"></span>
    </div>
    <img v-if="moodImg" class="stage-mood" :src="moodImg" alt="" draggable="false" />
    <p v-if="failed" class="stage-failed">{{ failed }}</p>
  </div>
</template>
