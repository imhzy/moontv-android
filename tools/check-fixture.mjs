// Test only the loopback fixture with its fixed disposable test credentials.
import assert from 'node:assert/strict'

const local = 'http://127.0.0.1:37891'
const cloud = 'http://127.0.0.1:37892'
let calls = 0
async function request(server, path, method, body, cookie = '') {
  const response = await fetch(server + '/api/' + path, {
    redirect: 'error', signal: AbortSignal.timeout(8000), method,
    headers: { 'Content-Type': 'application/json', cookie },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  assert.equal(response.status, 200, method + ' ' + path)
  calls++
  return response
}
async function session(server) {
  const login = await request(server, 'login', 'POST', { username: 'viewer', password: 'test' })
  const cookie = login.headers.get('set-cookie').split(';')[0]
  assert.equal((await login.json()).ok, true)
  return async (path, method = 'GET', body) => (await request(server, path, method, body, cookie)).json()
}
const localApi = await session(local)
assert.equal((await localApi('server-config')).StorageType, 'localstorage')
assert.equal((await localApi('tvbox/config?pwd=test')).sites.length, 3)
assert.ok((await localApi('tvbox/categories')).class.length >= 11)
assert.ok((await localApi('douban?type=tv&tag=hot')).list.length)
await localApi('logout', 'POST')
const primary = await session(cloud)
const second = await session(cloud)
assert.equal((await primary('server-config')).StorageType, 'redis')
const title = '星海漫游'
const q = encodeURIComponent(title)
const sources = await primary('search/resources')
assert.deepEqual(sources.map(s => s.key).sort(), ['one','two'])
assert.ok(sources.every(s => s.api === local + '/vod'))
assert.equal((await primary('search?q=' + q)).results.length, 2)
assert.equal((await primary('search/one?resourceId=one&q=' + q)).results[0].source, 'one')
assert.equal((await primary('detail?source=one&id=1')).episodes.length, 28)
const key = 'one+1'
const byKey = '?key=' + encodeURIComponent(key)
const favorite = { title, source_name: '一号片源', year: '2026', total_episodes: 28, cover: '', search_title: title }
const record = { ...favorite, index: 3, play_time: 45, total_time: 120, episode_title: '第3集' }
const following = { ...favorite, watched_episodes: 3 }
const config = { enable: true, intro_time: 9, outro_time: -8 }
const shelves = { favorites: { favorite }, playrecords: { record }, followings: { following }, skipconfigs: { config } }
for (const path of [...Object.keys(shelves), 'searchhistory']) {
  assert.equal(Object.keys(await primary(path)).length, 0, 'Use an empty, disposable loopback fixture')
}
for (const [path, payload] of Object.entries(shelves)) {
  assert.equal((await primary(path, 'POST', { key, ...payload })).success, true)
  const data = (await second(path))[key]
  for (const [prop, value] of Object.entries(Object.values(payload)[0])) assert.equal(data[prop], value, path + '.' + prop)
  if (path === 'favorites') assert.equal((await second(path + byKey)).title, title)
  await second(path + byKey, 'DELETE')
  assert.equal((await primary(path))[key], undefined)
  if (path === 'favorites' || path === 'playrecords') {
    await primary(path, 'POST', { key, ...payload })
    await second(path, 'DELETE')
    assert.deepEqual(await primary(path), {})
  }
}
const keyword = '星 + 海&日'
await primary('searchhistory', 'POST', { keyword })
assert.deepEqual(await second('searchhistory'), [keyword])
await second('searchhistory?keyword=' + encodeURIComponent(keyword), 'DELETE')
assert.deepEqual(await primary('searchhistory'), [])
await primary('searchhistory', 'POST', { keyword: title })
await second('searchhistory', 'DELETE')
assert.deepEqual(await primary('searchhistory'), [])
await primary('logout', 'POST')
await second('logout', 'POST')
console.log('Passed', calls, 'requests, two storage types and two independent account sessions.')
