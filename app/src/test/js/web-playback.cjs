// Run with node app/src/test/js/web-playback.cjs. Executes the controller's actual JS template.
const fs = require('node:fs')
const vm = require('node:vm')
const path = require('node:path')
const assert = require('node:assert/strict')
const file = path.join(__dirname, '../../main/java/com/aladdin/tv/vod/ui/VodWebPlayerController.kt')
const source = fs.readFileSync(file, 'utf8').split('fun executePlaybackCommand(')[1].split('"""')[1]
const video = {
  paused: true, duration: 70, currentTime: 12, readyState: 3, plays: 0, pauses: 0,
  play() { this.paused = false; this.plays++; return Promise.resolve() },
  pause() { this.paused = true; this.pauses++ }
}
const document = { querySelector: () => video, querySelectorAll: () => [] }
const context = vm.createContext({ window: {innerWidth: 1000, innerHeight: 600}, clearTimeout() {}, document })
function command(name) {
  return vm.runInContext(source.replaceAll('${command.name}', name).replaceAll('${remote}', 'true'), context)
}
for (let i = 0; i < 100; i++) {
  for (const name of ['PAUSE', 'PLAY', 'PLAY', 'PAUSE', 'PAUSE', 'TOGGLE', 'TOGGLE']) {
    const before = video.paused
    const result = JSON.parse(command(name))
    assert.equal(result.paused, name === 'TOGGLE' ? !before : name === 'PAUSE')
    assert.equal(video.paused, result.paused)
  }
}
assert.equal(video.plays, 200)
assert.equal(video.pauses, 200)

document.querySelector = () => null
const frame = {
  contentDocument: null,
  getBoundingClientRect: () => ({left: 100, top: 50, width: 800, height: 400})
}
document.querySelectorAll = selector => selector === 'iframe' ? [frame] : []
document.elementFromPoint = () => frame
assert.equal(command('PAUSE'), '')
assert.equal(command('PLAY'), '')
const point = JSON.parse(command('TOGGLE'))
assert.equal(point.tapX, 0.5)
assert.equal(point.tapY, 250 / 600)
document.elementFromPoint = () => null
assert.equal(command('TOGGLE'), '')
console.log('PASS 700 video commands and cross-origin frame targeting')
