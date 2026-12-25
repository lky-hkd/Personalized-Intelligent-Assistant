<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'

const emit = defineEmits(['pat', 'move', 'open'])

// 闲着的时候她自己找点事做，吃喝、起居、玩这几类都接进来了
const DAILY = [
  // 原来这十二个
  'phone', 'milk', 'noodle', 'brush', 'coffee', 'clean', 'mask', 'cat', 'bubble', 'work', 'write', 'knit',
  // 吃喝
  'toast', 'tanghulu', 'fridge', 'cake', 'orange', 'dumpling', 'grind', 'ketchup', 'choco',
  'salt', 'dough', 'cookie', 'ramen', 'icecream', 'icing',
  // 日常起居
  'bang', 'nail', 'fold', 'vacuum', 'ponytail', 'wring', 'ear', 'desk', 'luggage', 'shoes',
  'tail', 'dish', 'wash', 'lipstick', 'eyedrop', 'iron', 'bulb', 'nailart', 'bedsheet',
  // 娱乐休闲
  'lightstick', 'gum', 'game', 'gift', 'puzzle', 'tent', 'blocks', 'kite', 'paperplane',
  'horror', 'stargaze', 'dog', 'butterfly', 'fish', 'horse',
  // 第二批：才艺、工作、节令、情绪这些，素材本身是中文名，直接用中文当键
  '三球抛接', '下五子棋', '东张西望', '优雅女仆舞', '变鸽子', '可爱宅舞', '扑克魔术',
  '小提琴演奏', '吹笛子', '吹气球', '写代码', '写福字', '凭空生花', '动物环绕',
  '原地专心玩魔方', '原地小憩沉眠', '原地左转奔跑', '原地敲击桌面互动', '原地漂浮踏步',
  '原地跳跃抓碎头顶物品', '原地蹲下玩玩具汽车', '原地重力下蹲压缩', '小幅度原地360度旋转展示',
  '工作状态-原地踱步张望', '工作状态-垂头叹气冒汗', '工作状态-忙碌点按', '工作状态-思考冒泡',
  '工作状态-清点归档', '工作状态-雀跃庆祝', '待机呼吸休闲', '悠闲哼歌', '哈欠连天',
  '打瞌睡被惊醒', '深度思考碎碎念', '碎碎念-发呆碎碎念', '碎碎念-对屏碎碎念', '碎碎念-擦桌碎碎念',
  '点击回应-傲娇生气', '点击回应-害羞惊讶', '点击回应-开心跃动', '点击回应-挠痒咯咯笑', '点击回应-元气挥手',
  '吃Token', '吃早餐', '吃午餐', '吃晚餐', '吃白饭', '吃饺子', '吃汤圆', '吃年糕',
  '吃粽子', '吃西瓜', '吃青团', '吃重阳糕', '吃长寿面', '吃腊八粥', '吃糖葫芦', '吃大闸蟹',
  '大口吃零食', '涮火锅', '中秋赏月吃月饼', '堆雪人', '装点圣诞树', '讨糖南瓜灯',
  '放孔明灯', '放河灯', '插茱萸赏菊', '穿针乞巧', '收红包', '抽陀螺', '踢毽子', '荡秋千',
  '摇扇纳凉', '照镜子', '玩水枪', '舞狮头', '萌化小幽灵', '蓝鲸现世', '螃蟹走路',
  '用鲸鱼尾巴拍打地面', '鲸鱼吐泡泡特效', '被落叶淹没', '女仆屈膝礼仪', '整体换装试色',
  '是啊，吃什么', '轻快记录', '轻快摇摆舞', '余额-分文不剩', '余额-数金皱眉', '余额-袋空如洗',
  '余额-金袋叮当', '余额-钱袋如常', '余额-钱袋满溢',
]

// 每个动作一路 video，切动作只是换个显示，不用重新加载，切换不会闪
const ACTIONS = [
  'idle', 'talk', 'happy', 'shy', 'angry', 'tired', 'speechless', 'surprise', 'wave', 'walk',
  ...DAILY,
]
// 这几个是循环播的，其余播完自动回待机
const LOOPING = { idle: true, talk: true, walk: true }

const EMOTION_ACTION = {
  happy: 'happy',
  sad: 'tired',
  angry: 'angry',
  shy: 'shy',
  tired: 'tired',
  speechless: 'speechless',
  surprise: 'surprise',
}

// 动作面板上显示的中文名
const ACTION_LABELS = {
  idle: '发呆',
  talk: '说话',
  happy: '开心',
  shy: '害羞',
  angry: '生气',
  tired: '犯困',
  speechless: '无语',
  surprise: '惊讶',
  wave: '得意',
  walk: '走路',
  phone: '刷手机',
  milk: '摇奶茶',
  noodle: '煮泡面',
  brush: '刷牙',
  coffee: '手冲咖啡',
  clean: '擦窗户',
  mask: '敷面膜',
  cat: '逗猫',
  bubble: '吹泡泡',
  work: '加班',
  write: '写毛笔字',
  knit: '织毛衣',
  toast: '举杯敬酒',
  tanghulu: '举糖葫芦',
  fridge: '翻冰箱',
  cake: '切蛋糕',
  orange: '剥橘子',
  dumpling: '包饺子',
  grind: '磨咖啡',
  ketchup: '挤番茄酱',
  choco: '掰巧克力',
  salt: '撒盐调味',
  dough: '擀饺子皮',
  cookie: '烤饼干',
  ramen: '甩拉面',
  icecream: '舔冰淇淋',
  icing: '蛋糕裱花',
  bang: '剪刘海',
  nail: '剪指甲',
  fold: '叠衣服',
  vacuum: '吸尘器',
  ponytail: '扎马尾',
  wring: '拧抹布',
  ear: '掏耳朵',
  desk: '收拾书桌',
  luggage: '收拾行李',
  shoes: '整理鞋柜',
  tail: '梳理尾巴',
  dish: '洗碗',
  wash: '洗脸',
  lipstick: '涂口红',
  eyedrop: '滴眼药水',
  iron: '熨衣服',
  bulb: '换灯泡',
  nailart: '钉钉子挂画',
  bedsheet: '铺床单',
  lightstick: '应援打call',
  gum: '吹泡泡糖',
  game: '打游戏',
  gift: '拆礼物',
  puzzle: '拼拼图',
  tent: '搭帐篷',
  blocks: '搭积木',
  kite: '放风筝',
  paperplane: '放纸飞机',
  horror: '看恐怖片',
  stargaze: '看星星',
  dog: '逗狗',
  butterfly: '逗蝴蝶',
  fish: '钓鱼',
  horse: '骑木马',
}

const current = ref('')
const ready = ref(false)
const failed = ref('')
// 右键她弹出来的动作面板
const panelOpen = ref(false)

// 跑在 Electron 全屏透明窗里时，窗口本身不挪，拖动只是把她在这个窗里换个站位
const pet = typeof window !== 'undefined' && !!window.petAPI

const videos = {}
const hitBoxes = {}
let speaking = false
let offsetX = 0
let offsetY = 0
// 朝左走的时候把画面翻过来，不然像是倒着退
let facing = 1
// 鼠标这会儿算不算落在她身上，变了才通知主进程切穿透
let hit = false

function setVideo(name, el) {
  if (el) videos[name] = el
}

// 点击热区比画面大一圈，透明窗里只有有颜色的地方才接得住鼠标
function setHitBox(name, el) {
  if (el) hitBoxes[name] = el
}

// 动作一百多个，全挂上 src 会把内存和带宽撑爆
// 只有真要用的时候才把这段视频接上，用过的一直留着，超出上限再从最久没用的开始卸
const MAX_WARM = 48
// 这几个是随时可能切的，永远不卸
const ALWAYS_WARM = ['idle', 'talk', 'walk', 'happy', 'tired', 'angry', 'shy', 'speechless', 'surprise', 'wave']
const warmed = ref({})
let warmOrder = []

function warm(name) {
  if (warmed.value[name]) {
    const at = warmOrder.indexOf(name)
    if (at >= 0) warmOrder.splice(at, 1)
    warmOrder.push(name)
    return
  }
  warmed.value[name] = true
  warmOrder.push(name)
  while (warmOrder.length > MAX_WARM) {
    const eldest = warmOrder.find((item) => !ALWAYS_WARM.includes(item))
    if (!eldest) break
    warmOrder.splice(warmOrder.indexOf(eldest), 1)
    warmed.value[eldest] = false
  }
}

function videoSrc(name) {
  return warmed.value[name] ? '/pet/' + name + '.webm' : null
}

function play(name) {
  const target = videos[name]
  if (!target) return
  warm(name)
  for (const key in videos) {
    if (key !== name && !videos[key].paused) {
      videos[key].pause()
    }
  }
  target.loop = !!LOOPING[name]
  if (!LOOPING[name]) {
    try {
      target.currentTime = 0
    } catch (e) {
      // 还没加载完就先算了
    }
  }
  const p = target.play()
  if (p && p.catch) p.catch(() => {})
  current.value = name
  // 换动作后位置可能变，重新报一次给主进程
  if (typeof requestAnimationFrame === 'function') requestAnimationFrame(reportBox)
}

function backToIdle() {
  play(speaking ? 'talk' : 'idle')
}

function onEnded(name) {
  if (LOOPING[name]) return
  backToIdle()
}

// 说话换成说话动作，停下回待机，状态没变就不折腾
function setSpeaking(on) {
  const next = !!on
  if (next === speaking) return
  speaking = next
  // 要开口了就站住，别一边说话一边滑着走
  if (next && walking) {
    cancelWander()
    scheduleWander()
  }
  backToIdle()
}

function setEmotion(emotion) {
  const name = EMOTION_ACTION[emotion]
  if (!name) return
  play(name)
}

function resetExpression() {
  backToIdle()
}

function wave() {
  play('wave')
}

// 动作面板：打开期间窗口先别切回穿透，不然面板上的按钮点不到
function openPanel() {
  cancelWander()
  panelOpen.value = true
  if (pet) window.petAPI.setDrag(true)
}

function closePanel() {
  panelOpen.value = false
  if (pet) window.petAPI.setDrag(false)
  backToIdle()
  reportBox()
}

function pickAction(name) {
  panelOpen.value = false
  if (pet) window.petAPI.setDrag(false)
  play(name)
}

// 点一下 = 被戳到，顺便告诉上层算摸头；拖 = 拎着她走
let dragging = false
let moved = false
let startX = 0
let startY = 0
let baseX = 0
let baseY = 0
// 上一次点她的时间，用来自己判双击
let lastTapAt = 0

// 桌宠模式下她可以从屏幕一边走到另一边，普通页面里只是小幅挪一下
function dragLimit() {
  if (!pet) return { x: 240, y: 144 }
  const el = videos[current.value]
  const width = el ? el.clientWidth : 320
  const height = el ? el.clientHeight : 320
  return {
    x: Math.max(0, (window.innerWidth - width) / 2),
    y: Math.max(0, window.innerHeight - height),
  }
}

function clamp(value, min, max) {
  return Math.min(Math.max(value, min), max)
}

function applyOffset() {
  const flip = facing < 0 ? ' scaleX(-1)' : ''
  for (const key in hitBoxes) {
    hitBoxes[key].style.transform = 'translate(' + offsetX + 'px,' + offsetY + 'px)' + flip
  }
  emit('move', offsetX, offsetY)
  reportBox()
}

// 把她现在的位置报给主进程，主进程据此决定鼠标要不要穿透
// 报的是那圈实心热区，跟真正能点到的范围完全一致
function reportBox() {
  if (!pet || !window.petAPI) return
  const el = hitBoxes[current.value]
  if (!el) return
  const box = el.getBoundingClientRect()
  window.petAPI.setBox({
    left: box.left,
    top: box.top,
    right: box.right,
    bottom: box.bottom,
  })
}

// ===== 自己在桌面上溜达 =====
// 过二十来秒挑个随机点，播走路动画挪过去，路上位置一直在变就一边走一边报
const WALK_SPEED = 70
let wanderTimer = null
let walkTimer = null
let boxTicker = null
let walking = false

function scheduleWander() {
  if (!pet) return
  if (wanderTimer) clearTimeout(wanderTimer)
  wanderTimer = setTimeout(wanderSomewhere, 30000 + Math.random() * 40000)
}

// 隔一两分钟让她自己找点事做，正忙着说话、走路、被你抓着就先跳过这一轮
let dailyTimer = null

function scheduleDaily() {
  if (!pet) return
  if (dailyTimer) clearTimeout(dailyTimer)
  dailyTimer = setTimeout(() => {
    dailyTimer = null
    const free = !speaking && !walking && !dragging && !panelOpen.value && current.value === 'idle'
    const pick = DAILY[Math.floor(Math.random() * DAILY.length)]
    if (free) {
      // 先提前接上这段视频，等它有点缓冲了再演，免得演的时候还在读盘卡一下
      warm(pick)
      setTimeout(() => {
        if (!speaking && !walking && !dragging && !panelOpen.value && current.value === 'idle') {
          play(pick)
        }
      }, 900)
    }
    scheduleDaily()
  }, 50000 + Math.random() * 60000)
}

// 用户一动手就先停，别跟人抢她
function cancelWander() {
  if (wanderTimer) clearTimeout(wanderTimer)
  if (walkTimer) clearTimeout(walkTimer)
  if (boxTicker) clearInterval(boxTicker)
  wanderTimer = null
  walkTimer = null
  boxTicker = null
  if (walking) {
    // 走到一半被打断，先把脚下这一刻的位置读出来，免得她瞬移回去
    grabCurrentOffset()
    walking = false
    applyOffset()
  }
  for (const key in hitBoxes) hitBoxes[key].style.transition = ''
}

// 过渡动画走到一半时，transform 里存的是中间值，从矩阵里把 x/y 抠出来
function grabCurrentOffset() {
  const el = hitBoxes[current.value]
  if (!el) return
  const raw = getComputedStyle(el).transform
  const matched = raw && raw.match(/matrix\(([^)]+)\)/)
  if (!matched) return
  const parts = matched[1].split(',').map(Number)
  const matrixX = parts[4]
  const matrixY = parts[5]
  offsetX = facing < 0 ? -matrixX : matrixX
  offsetY = matrixY
}

function wanderSomewhere() {
  if (dragging || walking) {
    scheduleWander()
    return
  }
  const limit = dragLimit()
  let targetX = offsetX
  let targetY = offsetY
  // 挑个离现在够远的点，不然总在原地蹭
  for (let i = 0; i < 6; i++) {
    targetX = -limit.x + Math.random() * limit.x * 2
    targetY = -limit.y + Math.random() * limit.y
    if (Math.hypot(targetX - offsetX, targetY - offsetY) > 90) break
  }
  walkTo(targetX, targetY)
}

function walkTo(targetX, targetY) {
  const distance = Math.hypot(targetX - offsetX, targetY - offsetY)
  if (distance < 40) {
    scheduleWander()
    return
  }
  walking = true
  // 走远一点就多给点时间，但最多六秒，别让她爬半天
  const duration = Math.min(6000, Math.max(700, (distance / WALK_SPEED) * 1000))
  facing = targetX < offsetX ? -1 : 1
  play('walk')
  for (const key in videos) {
    hitBoxes[key].style.transition = 'transform ' + duration + 'ms linear'
    hitBoxes[key].style.transformOrigin = '50% 100%'
  }
  offsetX = targetX
  offsetY = targetY
  applyOffset()
  boxTicker = setInterval(reportBox, 40)
  walkTimer = setTimeout(() => {
    walking = false
    clearInterval(boxTicker)
    boxTicker = null
    for (const key in hitBoxes) hitBoxes[key].style.transition = ''
    backToIdle()
    reportBox()
    scheduleWander()
  }, duration + 80)
}

function onPointerDown(event) {
  // 右键弹动作面板，想让她做什么就挑一个
  if (event.button === 2) {
    event.preventDefault()
    openPanel()
    return
  }
  // 第一下点了会换表情，等于换了块热区，浏览器自己合不出双击，这里在按下时自己算
  const now = Date.now()
  if (now - lastTapAt < 600) {
    lastTapAt = 0
    console.log('[stage] 双击 开聊天窗')
    emit('open')
    return
  }
  lastTapAt = now
  cancelWander()
  dragging = true
  moved = false
  startX = event.clientX
  startY = event.clientY
  baseX = offsetX
  baseY = offsetY
  if (pet) window.petAPI.setDrag(true)
  window.addEventListener('pointermove', onPointerMove)
  window.addEventListener('pointerup', onPointerUp)
}

function onPointerMove(event) {
  if (!dragging) return
  const dx = event.clientX - startX
  const dy = event.clientY - startY
  if (!moved && Math.hypot(dx, dy) > 6) moved = true
  if (!moved) return
  const limit = dragLimit()
  offsetX = clamp(baseX + dx, -limit.x, limit.x)
  if (pet) {
    // 她本来就站在最底下，只能往上走
    offsetY = clamp(baseY + dy, -limit.y, 0)
  } else {
    offsetY = clamp(baseY + dy, -limit.y, limit.y)
  }
  applyOffset()
}

function onPointerUp(event) {
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
  const wasDrag = moved
  dragging = false
  moved = false
  if (pet) window.petAPI.setDrag(false)
  if (wasDrag) {
    scheduleWander()
    return
  }
  play('surprise')
  emit('pat')
  scheduleWander()
}

let moveLogs = 0

onMounted(() => {
  // 常用的十来个先接上，剩下的等真用到了再加载
  ALWAYS_WARM.forEach(warm)
  play('idle')
  if (pet) {
    reportBox()
    window.addEventListener('resize', reportBox)
    // 刚上桌先站一会儿，再开始自己溜达
    scheduleWander()
    scheduleDaily()
    if (window.petAPI.onLocked) {
      window.petAPI.onLocked((locked) => {
        if (locked) hit = false
      })
    }
  }
})

onBeforeUnmount(() => {
  cancelWander()
  if (dailyTimer) clearTimeout(dailyTimer)
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
  window.removeEventListener('resize', reportBox)
  if (pet && window.petAPI) window.petAPI.setDrag(false)
  for (const key in videos) {
    videos[key].pause()
  }
})

defineExpose({ setSpeaking, setEmotion, resetExpression, wave, ready })
</script>

<template>
  <div class="stage-video">
    <div
      v-for="name in ACTIONS"
      :key="name"
      :ref="(el) => setHitBox(name, el)"
      class="stage-hit"
      :class="{ on: current === name }"
      @pointerdown="onPointerDown"
    >
      <video
        :ref="(el) => setVideo(name, el)"
        class="stage-video-el"
        :class="{ on: current === name }"
        :src="videoSrc(name)"
        :preload="warmed[name] ? 'auto' : 'none'"
        muted
        playsinline
        @ended="onEnded(name)"
        @canplay="ready = true"
        @error="failed = '动画加载失败：' + name"
      ></video>
    </div>
    <p v-if="failed" class="stage-failed">{{ failed }}</p>

    <!-- 右键她弹出来，挑一个就让她做 -->
    <div v-if="panelOpen" class="pet-panel" @pointerdown.stop @contextmenu.stop.prevent>
      <div class="pet-panel-head">
        <span>让她做点什么</span>
        <button class="pet-panel-x" @click="closePanel">×</button>
      </div>
      <div class="pet-panel-grid">
        <button
          v-for="name in ACTIONS"
          :key="'pick-' + name"
          class="pet-panel-btn"
          :class="{ on: current === name }"
          @click="pickAction(name)"
        >
          {{ ACTION_LABELS[name] || name }}
        </button>
      </div>
    </div>
  </div>
</template>
