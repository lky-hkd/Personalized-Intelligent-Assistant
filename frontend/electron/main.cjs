const { app, BrowserWindow, Tray, Menu, screen, ipcMain, nativeImage, globalShortcut } = require('electron')
const path = require('path')
const http = require('http')
const fs = require('fs')

// 开发时前端跑在 5173；打包后起个本地小服务托管 dist，顺便把 /api 转给 8081
const DEV_URL = process.env.PET_URL || 'http://localhost:5173'
let APP_URL = DEV_URL

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.png': 'image/png',
  '.webp': 'image/webp',
  '.jpg': 'image/jpeg',
  '.svg': 'image/svg+xml',
  '.webm': 'video/webm',
  '.mp4': 'video/mp4',
  '.mp3': 'audio/mpeg',
  '.wav': 'audio/wav',
  '.woff2': 'font/woff2',
  '.model3': 'application/json',
}

// 打包后前端就是一堆静态文件，这里起个只监听本机的小服务
// 页面里那些 /api 请求原样转给后端 8081，前端一行代码都不用改
function startStaticServer(root) {
  return new Promise((resolve) => {
    const server = http.createServer((req, res) => {
      const urlPath = decodeURIComponent((req.url || '/').split('?')[0])
      if (urlPath.startsWith('/api/')) {
        const proxyReq = http.request(
          {
            host: '127.0.0.1',
            port: 8081,
            path: req.url,
            method: req.method,
            headers: req.headers,
          },
          (proxyRes) => {
            res.writeHead(proxyRes.statusCode || 502, proxyRes.headers)
            proxyRes.pipe(res)
          },
        )
        proxyReq.on('error', () => {
          res.writeHead(502, { 'Content-Type': 'application/json; charset=utf-8' })
          res.end('{"error":"后端没启动"}')
        })
        req.pipe(proxyReq)
        return
      }
      const filePath = path.join(root, urlPath === '/' ? 'index.html' : urlPath)
      fs.readFile(filePath, (err, data) => {
        if (!err) {
          res.writeHead(200, {
            'Content-Type': MIME[path.extname(filePath).toLowerCase()] || 'application/octet-stream',
          })
          res.end(data)
          return
        }
        fs.readFile(path.join(root, 'index.html'), (err2, html) => {
          if (err2) {
            res.writeHead(404)
            res.end('not found')
            return
          }
          res.writeHead(200, { 'Content-Type': MIME['.html'] })
          res.end(html)
        })
      })
    })
    server.listen(0, '127.0.0.1', () => resolve(server.address().port))
  })
}

let petWin = null
let chatWin = null
let tray = null
// 锁定 = 整屏穿透，连她自己也点不到，被挡住鼠标时一键放开
let locked = false

function createPetWindow() {
  // 用 bounds 而不是 workArea，这样她能被拖到任务栏上面去
  const { bounds } = screen.getPrimaryDisplay()
  petWin = new BrowserWindow({
    x: bounds.x,
    y: bounds.y,
    width: bounds.width,
    height: bounds.height,
    frame: false,
    transparent: true,
    backgroundColor: '#00000000',
    resizable: false,
    movable: false,
    minimizable: false,
    maximizable: false,
    fullscreenable: false,
    skipTaskbar: true,
    hasShadow: false,
    alwaysOnTop: true,
    // 抢焦点的话点她一下就会把你正在用的窗口切走，很难受
    focusable: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.cjs'),
      contextIsolation: true,
      // 窗口一直盖在桌面上，别让后台节流把动画冻住
      backgroundThrottling: false,
    },
  })
  // screen-saver 这一级才盖得住任务栏
  petWin.setAlwaysOnTop(true, 'screen-saver')
  petWin.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: false })
  // 默认整屏穿透，主进程盯着鼠标，落在她身上才把点击接住
  petWin.setIgnoreMouseEvents(true)
  petWin.loadURL(APP_URL + '/?pet=1')
  // 把页面里的日志转到终端，桌宠没 DevTools，出问题全指望这个
  petWin.webContents.on('console-message', (event, level, message) => {
    console.log('[renderer] ' + message)
  })
  petWin.on('closed', () => {
    petWin = null
  })
  // 多屏想跟过去的话，这里要在每块屏各开一个窗口，现在先只覆盖主屏
}

function createChatWindow() {
  if (chatWin && !chatWin.isDestroyed()) {
    chatWin.show()
    chatWin.focus()
    return
  }
  chatWin = new BrowserWindow({
    width: 980,
    height: 760,
    minWidth: 720,
    minHeight: 560,
    backgroundColor: '#070812',
    title: '大肥鱼',
    webPreferences: {
      preload: path.join(__dirname, 'preload.cjs'),
      contextIsolation: true,
      // 开屏片头是视频，窗口被挡在后面时别让后台节流把播放冻住
      backgroundThrottling: false,
    },
  })
  chatWin.loadURL(APP_URL + '/')
  // 聊天窗里有完整的她，桌面那只先收起来，不然一直盖在聊天窗上面
  hidePet()
  chatWin.on('closed', () => {
    chatWin = null
    showPet()
  })
}

// 不真的 hide 窗口，只把不透明度压到 0
// Windows 上窗口藏起来再显示，之前设的穿透状态会丢，鼠标就点不动了
let petShown = true

function showPet() {
  if (!petWin || petWin.isDestroyed()) return
  petShown = true
  petWin.setOpacity(1)
  petWin.setAlwaysOnTop(true, 'screen-saver')
  hit = false
  leftAt = 0
  petWin.setIgnoreMouseEvents(true)
}

function hidePet() {
  if (!petWin || petWin.isDestroyed()) return
  petShown = false
  hit = false
  leftAt = 0
  petWin.setIgnoreMouseEvents(true)
  petWin.setOpacity(0)
}

function togglePet() {
  if (!petWin) {
    createPetWindow()
    return
  }
  if (petShown) {
    hidePet()
  } else {
    showPet()
  }
}

// 锁定后鼠标整屏穿透，她也不吃点击，方便你去点被挡住的东西
function setLocked(next) {
  locked = !!next
  if (!petWin || petWin.isDestroyed()) return
  petWin.setIgnoreMouseEvents(locked || !hit)
  petWin.webContents.send('pet:locked', locked)
  if (tray) refreshTrayMenu()
}

function buildTray() {
  const iconPath = path.join(__dirname, 'tray.png')
  let icon = nativeImage.createFromPath(iconPath)
  if (icon.isEmpty()) {
    icon = nativeImage.createEmpty()
  }
  tray = new Tray(icon)
  tray.setToolTip('大肥鱼')
  refreshTrayMenu()
  tray.on('double-click', createChatWindow)
}

function refreshTrayMenu() {
  if (!tray) return
  const menu = Menu.buildFromTemplate([
    { label: petWin && petWin.isVisible() ? '藏起她' : '显示她', click: togglePet },
    { label: '打开聊天', click: createChatWindow },
    { type: 'separator' },
    {
      label: '鼠标锁定（整屏穿透）',
      type: 'checkbox',
      checked: locked,
      click: (item) => setLocked(item.checked),
    },
    {
      label: '开机自启',
      type: 'checkbox',
      checked: app.getLoginItemSettings().openAtLogin,
      click: (item) => app.setLoginItemSettings({ openAtLogin: item.checked }),
    },
    { type: 'separator' },
    { label: '退出', click: () => app.quit() },
  ])
  tray.setContextMenu(menu)
}

// 前端把这会儿她的包围盒（相对窗口的 CSS 像素）报上来，主进程自己盯鼠标
let petBox = null
// 拖动中不切回穿透，不然拖一半点击就丢了
let petDragging = false
let hit = false
let hitTimer = null
// 前后端报上来的那块热区本身已经比画面上大一圈，这里不再外扩
const HIT_PAD = 0
// 鼠标离开后别立刻恢复穿透，人手上总有点抖，来回切会把点击吞掉
const LEAVE_GRACE = 400
let leftAt = 0

let boxLogged = false

ipcMain.on('pet:set-box', (event, box) => {
  petBox = box
  if (!boxLogged) {
    boxLogged = true
    console.log('[pet] 她的位置 ' + JSON.stringify(box))
  }
})

// 输入条在她脑袋上方，不在这圈热区里，单独报一块，不然鼠标移过去就被穿透了
let petSayBox = null
let sayBoxLogged = false

ipcMain.on('pet:set-say-box', (event, box) => {
  petSayBox = box
  if (!sayBoxLogged && box) {
    sayBoxLogged = true
    console.log('[pet] 输入条位置 ' + JSON.stringify(box))
  }
})

ipcMain.on('pet:set-drag', (event, dragging) => {
  petDragging = !!dragging
})

// forward 那套 mousemove 不太靠谱，直接查系统鼠标位置最实在
function watchCursor() {
  if (hitTimer) clearInterval(hitTimer)
  hitTimer = setInterval(() => {
    if (!petWin || petWin.isDestroyed() || !petShown) return
    if (locked) {
      if (!hit) return
      hit = false
      petWin.setIgnoreMouseEvents(true)
      return
    }
    if (petDragging) {
      if (hit) return
      hit = true
      petWin.setIgnoreMouseEvents(false)
      return
    }
    if (!petBox && !petSayBox) return
    const cursor = screen.getCursorScreenPoint()
    const bounds = petWin.getBounds()
    const inRect = (box) =>
      !!box &&
      cursor.x >= bounds.x + box.left - HIT_PAD &&
      cursor.x <= bounds.x + box.right + HIT_PAD &&
      cursor.y >= bounds.y + box.top - HIT_PAD &&
      cursor.y <= bounds.y + box.bottom + HIT_PAD
    // 她身上和输入条上都要接住鼠标，其余地方全穿透
    const inside = inRect(petBox) || inRect(petSayBox)
    if (inside) {
      leftAt = 0
      if (hit) return
      hit = true
      petWin.setIgnoreMouseEvents(false)
      console.log('[pet] 鼠标在她身上：true')
      return
    }
    if (!hit) return
    if (!leftAt) {
      leftAt = Date.now()
      return
    }
    if (Date.now() - leftAt < LEAVE_GRACE) return
    leftAt = 0
    hit = false
    petWin.setIgnoreMouseEvents(true)
    console.log('[pet] 鼠标在她身上：false')
  }, 20)
}

ipcMain.on('pet:open-chat', () => {
  createChatWindow()
})

// 平时窗口不可聚焦（点她不会抢走你正在用的窗口）
// 要在桌面输入框里打字时才临时打开，打完再关回去
ipcMain.on('pet:focus', (event, on) => {
  if (!petWin || petWin.isDestroyed()) return
  if (on) {
    petWin.setFocusable(true)
    petWin.focus()
  } else {
    petWin.setFocusable(false)
  }
})

ipcMain.on('pet:toggle-lock', () => {
  setLocked(!locked)
})

app.whenReady().then(async () => {
  // 打包之后前端不再靠 vite，直接读 dist 里的静态文件
  if (app.isPackaged || process.env.PET_USE_DIST === '1') {
    const distDir = path.join(__dirname, '..', 'dist')
    if (fs.existsSync(path.join(distDir, 'index.html'))) {
      const port = await startStaticServer(distDir)
      APP_URL = 'http://127.0.0.1:' + port
      console.log('[app] 前端走本地服务 ' + APP_URL)
    }
  }
  // 去掉 Electron 自带的英文菜单栏，聊天窗看着才像个正经应用
  Menu.setApplicationMenu(null)
  createPetWindow()
  buildTray()
  watchCursor()
  // 全局应急快捷键：被鼠标挡住时按一下就放开
  globalShortcut.register('Control+Shift+H', () => setLocked(!locked))
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createPetWindow()
  })
})

app.on('will-quit', () => {
  if (hitTimer) clearInterval(hitTimer)
  globalShortcut.unregisterAll()
})

// 关掉聊天窗口不退出，宠物还在桌上站着
app.on('window-all-closed', () => {})
