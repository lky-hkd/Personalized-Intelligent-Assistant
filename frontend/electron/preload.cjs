const { contextBridge, ipcRenderer } = require('electron')

// 全屏透明窗口：鼠标默认穿透，这里只暴露几个必要的动作
contextBridge.exposeInMainWorld('petAPI', {
  // 她这会儿在窗口里的位置，主进程照着这个范围判断鼠标有没有落到她身上
  setBox: (box) => ipcRenderer.send('pet:set-box', box),
  // 脑袋上方那条输入框，也要能接住鼠标，单独报一块
  setSayBox: (box) => ipcRenderer.send('pet:set-say-box', box),
  // 拖动期间别切回穿透，不然鼠标一滑手把点击丢了
  setDrag: (dragging) => ipcRenderer.send('pet:set-drag', !!dragging),
  openChat: () => ipcRenderer.send('pet:open-chat'),
  // 要在桌上输入框打字时临时让窗口能聚焦，打完就还回去
  focusSelf: (on) => ipcRenderer.send('pet:focus', !!on),
  toggleLock: () => ipcRenderer.send('pet:toggle-lock'),
  onLocked: (handler) => ipcRenderer.on('pet:locked', (event, locked) => handler(!!locked)),
})
