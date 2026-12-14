// Offline Chromium integration test. Pass a local video longer than 30 seconds and a fresh browser profile directory.
const fs = require('node:fs')
const path = require('node:path')
const { pathToFileURL } = require('node:url')
const { spawn } = require('node:child_process')
const assert = require('node:assert/strict')
const [media, profile] = process.argv.slice(2)
const src = fs.readFileSync(path.join(__dirname, '../../main/java/com/aladdin/tv/vod/ui/VodWebPlayerController.kt'), 'utf8')
const template = name => src.split('fun ' + name + '(')[1].split('"""')[1]
const command = name => template('executePlaybackCommand').replaceAll('${command.name}', name).replaceAll('${remote}', 'true')
const readiness = template('remoteReadinessScript')
const seek = sec => template('seekTo').replaceAll('$safeSec', sec).replace('$skipGuard', '').replace('$maxTailMargin','2')
const end = template('probePlaybackEnd').replaceAll('$rateStr','1')
const health = template('probePlaybackHealth').replaceAll('$rateStr','1').replaceAll('${guard.opaque}','false').replaceAll('${autoTapAttempts < 2}', 'false')
const snapshot = template('queryPlaybackSnapshot')
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
async function until(fn, limit = 6000) {
  const deadline = Date.now() + limit
  while (Date.now() < deadline) {
    if (await fn()) return
    await sleep(60)
  }
  throw Error('Timeout waiting for ' + fn)
}
async function run() {
  assert(fs.statSync(media).isFile())
  fs.mkdirSync(profile)
  const page = path.join(profile,'test.html')
  fs.writeFileSync(page, '<!doctype html><video id="movie" muted preload="auto" src="' + pathToFileURL(media).href + '"></video>')
  const edge = spawn(process.env.EDGE_EXE || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    ['--headless=new','--no-first-run','--disable-background-networking','--disable-gpu','--user-data-dir='+path.resolve(profile),
     '--remote-debugging-address=127.0.0.1','--remote-debugging-port=0',pathToFileURL(page).href],
    { windowsHide:true, stdio:'ignore' })
  let socket
  try {
    const portFile = path.join(profile,'DevToolsActivePort')
    await until(() => fs.existsSync(portFile))
    const port = fs.readFileSync(portFile,'utf8').split(/\s/)[0]
    let tab
    await until(async () => {
      const tabs = await (await fetch('http://127.0.0.1:'+port+'/json/list')).json()
      return tab = tabs.find(t=>t.type==='page' && t.url===pathToFileURL(page).href)
    })
    socket = new WebSocket(tab.webSocketDebuggerUrl)
    await until(() => socket.readyState === 1)
    let id = 0
    function send(method,params={}) {
      return new Promise((resolve,reject)=>{
        const seq = ++id
        const timer = setTimeout(()=>reject(Error('No response '+method)),8000)
        socket.onmessage = event => {
          const msg = JSON.parse(event.data)
          if (msg.id !== seq) return
          clearTimeout(timer)
          if (msg.error || msg.result.exceptionDetails) reject(Error(event.data))
          else resolve(msg.result)
        }
        socket.send(JSON.stringify({id:seq,method,params}))
      })
    }
    const evaluate = async expression => (await send('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true})).result.value
    const read = async js => JSON.parse(await evaluate(js))
    await until(()=>evaluate('movie.readyState >= 2'))
    const duration = await evaluate('movie.duration')
    const mediaUrl = await evaluate('movie.src')
    assert(duration>30)
    console.log('Loaded',duration,'seconds',await evaluate('navigator.userAgent'))
    await read(command('PLAY'))
    await until(()=>evaluate('movie.currentTime>0.45 && movie.getVideoPlaybackQuality().totalVideoFrames>0'))
    assert((await read(health)).playing)
    await read(command('PLAY'))
    await read(command('PAUSE'))
    await read(command('PAUSE'))
    const paused = await evaluate('movie.currentTime')
    await read(health)
    await sleep(500)
    assert.equal(await evaluate('movie.currentTime'),paused)
    console.log('PASS play, decode, dedicated commands, hold pause',paused)
    await read(seek(15))
    await until(()=>evaluate('!movie.seeking && movie.currentTime===15'))
    assert.equal((await read(snapshot)).cur,15)
    await read(command('TOGGLE'))
    await until(()=>evaluate('movie.currentTime>15.25'))
    await read(seek(Math.floor(duration)-2))
    await until(()=>evaluate('movie.ended'))
    const result = await read(end)
    assert(result.ended)
    console.log('PASS seek, resume, real media ended',result)
    await evaluate('movie.remove()')
    assert.equal(await evaluate(snapshot),'')
    assert.equal(await evaluate(readiness), 0)
    console.log('PASS detached video')
    const autoplayHtml = '<video id="movie" muted autoplay src="'+mediaUrl+'"></video>'
    await evaluate('document.body.innerHTML='+JSON.stringify(autoplayHtml)+';true')
    await until(()=>evaluate('movie.currentTime>0.25'))
    assert.equal(await evaluate(readiness), 2)
    await evaluate('movie.pause();movie.remove()')
    assert.equal(await evaluate(readiness), 0)
    console.log('PASS detected autoplay before deferred OK and cleared readiness on removal')
    await send('Emulation.setTouchEmulationEnabled', { enabled:true })
    async function touch(point) {
      const [w,h] = await evaluate('[innerWidth,innerHeight]')
      const x = point.tapX*w, y = point.tapY*h
      assert(x>0 && x<w && y>0 && y<h)
      await send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x,y}]})
      await sleep(55)
      await send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]})
    }
    const child = '<button style="position:fixed;inset:0;width:100%;height:100%" onclick="parent.postMessage(event.isTrusted,\'*\')">Play</button>'
    await evaluate(`window.tapped=false;onmessage=e=>window.tapped=e.data;
      var frame=document.createElement('iframe');frame.style='position:fixed;inset:0;width:100%;height:100%;border:0';
      frame.onload=()=>window.frameLoaded=true;frame.sandbox='allow-scripts';frame.srcdoc=${JSON.stringify(child)};document.body.append(frame);true`)
    assert.equal(await evaluate(readiness), 0)
    await until(async ()=>await evaluate(readiness) === 3)
    assert(await evaluate('window.frameLoaded && frame.contentDocument===null'))
    await touch(await read(command('TOGGLE')))
    await until(()=>evaluate('window.tapped===true'))
    await evaluate('frame.remove()')
    console.log('PASS opaque iframe accepted trusted touch')
    const pageHtml = '<video id="movie" muted preload="auto" src="'+mediaUrl+'"></video>'+
      '<button aria-label="Play" style="position:fixed;left:13%;top:62%;width:90px;height:44px" onclick="window.trusted=event.isTrusted;movie.play();this.remove()">Play</button>'
    for (let i=0;i<6;i++) {
      await evaluate('window.trusted=false;setTimeout(()=>document.body.innerHTML='+JSON.stringify(pageHtml)+',350);true')
      assert.equal(await evaluate(readiness), 0)
      await until(async ()=>await evaluate(readiness) > 0)
      await touch(await read(command('TOGGLE')))
      await until(()=>evaluate('window.trusted && movie.currentTime>0.15'))
      assert.equal(await evaluate(readiness), 2)
      if (i===5) {
        await until(()=>evaluate('movie.ended'), 45000)
        assert((await read(end)).ended)
        console.log('PASS continuous playback through end',await evaluate('movie.getVideoPlaybackQuality().totalVideoFrames'))
      }
      await evaluate('movie.pause();movie.remove()')
      assert.equal(await evaluate(snapshot),'')
    }
    console.log('PASS six open/touch/play/remove cycles')
  } finally {
    if(socket?.readyState===1) {
      socket.send(JSON.stringify({id:99999,method:'Browser.close'}))
      await sleep(350)
      socket.close()
    }
    if(edge.exitCode===null) edge.kill()
  }
}
run().catch(e=>{console.error(e);process.exitCode=1})
