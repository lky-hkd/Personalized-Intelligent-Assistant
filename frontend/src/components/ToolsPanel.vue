<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'

const emit = defineEmits(['remind'])

const tab = ref('todo')
const todos = ref([])
const notes = ref([])
const newTodo = ref('')
const newTodoAt = ref('')
const newNote = ref('')
const busy = ref(false)

// ===== 番茄钟 =====
const FOCUS_MIN = 25
const BREAK_MIN = 5
const mode = ref('focus')
const left = ref(FOCUS_MIN * 60)
const running = ref(false)
let ticker = null

const clock = computed(() => {
  const m = Math.floor(left.value / 60)
  const s = left.value % 60
  return String(m).padStart(2, '0') + ':' + String(s).padStart(2, '0')
})

const modeLabel = computed(() => (mode.value === 'focus' ? '专注中' : '休息中'))

function stopTicker() {
  if (ticker) clearInterval(ticker)
  ticker = null
  running.value = false
}

function togglePomodoro() {
  if (running.value) {
    stopTicker()
    return
  }
  running.value = true
  ticker = setInterval(() => {
    if (left.value > 0) {
      left.value--
      return
    }
    if (mode.value === 'focus') {
      mode.value = 'break'
      left.value = BREAK_MIN * 60
      emit('remind', '专注结束了 起来动一动 五分钟')
    } else {
      mode.value = 'focus'
      left.value = FOCUS_MIN * 60
      stopTicker()
      emit('remind', '休息完了 回来继续吧')
    }
  }, 1000)
}

function resetPomodoro() {
  stopTicker()
  mode.value = 'focus'
  left.value = FOCUS_MIN * 60
}

async function loadAll() {
  try {
    const res = await fetch('/api/tools/all')
    if (!res.ok) return
    const data = await res.json()
    todos.value = data.todos || []
    notes.value = data.notes || []
  } catch (e) {
    // 后端没起来就先空着
  }
}

async function addTodo() {
  const text = newTodo.value.trim()
  if (!text || busy.value) return
  busy.value = true
  try {
    let dueAt = null
    if (newTodoAt.value) {
      const t = new Date(newTodoAt.value).getTime()
      if (Number.isFinite(t)) dueAt = t
    }
    await fetch('/api/tools/todo', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ text, dueAt }),
    })
    newTodo.value = ''
    newTodoAt.value = ''
    await loadAll()
  } finally {
    busy.value = false
  }
}

async function toggleTodo(item) {
  await fetch('/api/tools/todo/toggle', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ id: item.id }),
  })
  await loadAll()
}

async function removeTodo(item) {
  await fetch('/api/tools/todo/remove', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ id: item.id }),
  })
  await loadAll()
}

async function addNote() {
  const text = newNote.value.trim()
  if (!text) return
  await fetch('/api/tools/note', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ text }),
  })
  newNote.value = ''
  await loadAll()
}

async function removeNote(item) {
  await fetch('/api/tools/note/remove', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ id: item.id }),
  })
  await loadAll()
}

function dueText(item) {
  if (!item.dueAt) return ''
  const d = new Date(item.dueAt)
  const now = new Date()
  const sameDay = d.toDateString() === now.toDateString()
  const hh = String(d.getHours()).padStart(2, '0')
  const mm = String(d.getMinutes()).padStart(2, '0')
  const day = sameDay ? '今天' : (d.getMonth() + 1) + '月' + d.getDate() + '日'
  return day + ' ' + hh + ':' + mm
}

onMounted(loadAll)

onBeforeUnmount(stopTicker)
</script>

<template>
  <div class="tools-panel">
    <div class="tools-tabs">
      <button class="tools-tab" :class="{ on: tab === 'todo' }" @click="tab = 'todo'">
        待办 <span v-if="todos.filter((t) => !t.done).length" class="tools-badge">{{ todos.filter((t) => !t.done).length }}</span>
      </button>
      <button class="tools-tab" :class="{ on: tab === 'note' }" @click="tab = 'note'">便签</button>
      <button class="tools-tab" :class="{ on: tab === 'timer' }" @click="tab = 'timer'">番茄钟</button>
    </div>

    <!-- 待办 -->
    <div v-if="tab === 'todo'" class="tools-body">
      <div class="tools-row">
        <input v-model="newTodo" class="tools-input" placeholder="要做点什么" @keyup.enter="addTodo" />
        <input v-model="newTodoAt" class="tools-time" type="datetime-local" />
        <button class="tools-add" @click="addTodo">加</button>
      </div>
      <p v-if="!todos.length" class="tools-empty">还没有待办 跟她说一句「明天提醒我去取快递」也会记在这</p>
      <ul class="tools-list">
        <li v-for="item in todos" :key="item.id" class="tools-item" :class="{ done: item.done }">
          <button class="tools-check" :class="{ on: item.done }" @click="toggleTodo(item)"></button>
          <div class="tools-item-main">
            <span class="tools-item-text">{{ item.text }}</span>
            <span v-if="item.dueAt" class="tools-item-due">{{ dueText(item) }}</span>
          </div>
          <button class="tools-del" @click="removeTodo(item)">×</button>
        </li>
      </ul>
    </div>

    <!-- 便签 -->
    <div v-if="tab === 'note'" class="tools-body">
      <div class="tools-row">
        <input v-model="newNote" class="tools-input" placeholder="随手记一句" @keyup.enter="addNote" />
        <button class="tools-add" @click="addNote">记</button>
      </div>
      <p v-if="!notes.length" class="tools-empty">说「记个笔记 …」也会存到这</p>
      <ul class="tools-list">
        <li v-for="item in notes" :key="item.id" class="tools-item note">
          <div class="tools-item-main">
            <span class="tools-item-text">{{ item.text }}</span>
          </div>
          <button class="tools-del" @click="removeNote(item)">×</button>
        </li>
      </ul>
    </div>

    <!-- 番茄钟 -->
    <div v-if="tab === 'timer'" class="tools-body timer">
      <p class="timer-mode">{{ modeLabel }}</p>
      <p class="timer-clock">{{ clock }}</p>
      <div class="timer-actions">
        <button class="tools-add" @click="togglePomodoro">{{ running ? '暂停' : '开始' }}</button>
        <button class="tools-ghost" @click="resetPomodoro">重来</button>
      </div>
      <p class="tools-empty">一轮二十五分钟 结束叫你休息五分钟</p>
    </div>
  </div>
</template>
