// Run from an isolated MoonTV src copy, see docs/testing.md. No real user data.
import http from 'node:http'
import fs from 'node:fs'
import { NextRequest } from 'next/server'
import { middleware } from './src/middleware'
import { POST as login } from './src/app/api/login/route'
import { GET as config } from './src/app/api/server-config/route'
import { GET as sources } from './src/app/api/search/resources/route'
import { GET as search } from './src/app/api/search/route'
import { GET as single } from './src/app/api/search/one/route'
import { GET as tvbox } from './src/app/api/tvbox/config/route'
import { GET as categories } from './src/app/api/tvbox/categories/route'
import { GET as detail } from './src/app/api/detail/route'

import * as fav from './src/app/api/favorites/route'
import * as follow from './src/app/api/followings/route'
import * as progress from './src/app/api/playrecords/route'
import * as skip from './src/app/api/skipconfigs/route'
import * as history from './src/app/api/searchhistory/route'
import { POST as logout } from './src/app/api/logout/route'

const port = Number(process.env.PORT || '37891')
const origin = 'http://127.0.0.1:' + port
const account = { '/api/favorites': fav, '/api/followings': follow, '/api/playrecords': progress,
  '/api/skipconfigs': skip, '/api/searchhistory': history }
const routes = { '/api/login': login, '/api/logout': logout, '/api/server-config': config,
  '/api/search/resources': sources, '/api/search': search, '/api/search/one': single, '/api/detail': detail,
  '/api/tvbox/config': tvbox, '/api/tvbox/categories': categories }
const titles = ['星海漫游', '雪境', '白昼尽头', '山河入梦', '远方来信', '银河旅人', '信号', '云的边界']
const replies = ['云海好美', '来了来了', '这段镜头好棒', '红米电视测试', '注意右边的细节', '下一集见', '一起看星星']
http.createServer(async (req, res) => {
  try {
    const u = new URL(req.url!, origin), path = u.pathname
    const data = []
    for await (const chunk of req) data.push(chunk)
    const body = Buffer.concat(data)
    console.log(req.method, path)
    const reply = (value: unknown) => {
      res.setHeader('Content-Type', 'application/json')
      res.end(JSON.stringify(value))
    }
    const request = new NextRequest(u, {method: req.method, headers: req.headers as any, body: body.length ? body : undefined})
    if (path === '/vod') {
      const id = Number(u.searchParams.get('ids') || 1)
      return reply({list: [{vod_id:id, vod_name:u.searchParams.get('wd') || titles[id-1], vod_year:'2026',
        vod_pic:origin+'/orbit.jpg', type_name:'科幻', vod_content:'一位独行的旅人踏上冰封星球，在遥远的山脊等待第一束晨光。',
        vod_play_url:Array.from({length:28},(_,i)=>'第'+(i+1)+'集$'+origin+'/demo.m3u8').join('#')}]})
    }
    if (/^\/demo(\d+\.ts|\.m3u8)$/.test(path) || path === '/orbit.jpg') {
      res.setHeader('Content-Type', path.endsWith('jpg') ? 'image/jpeg' : path.endsWith('ts') ? 'video/mp2t' : 'application/vnd.apple.mpegurl')
      return fs.createReadStream(path.slice(1)).pipe(res)
    }
    if (path === '/local.m3u') return res.end('#EXTM3U\n#EXTINF:-1 group-title="测试",频道一\n'+origin+'/demo.m3u8\n#EXTINF:-1,频道二\n'+origin+'/demo.m3u8')
    if (path === '/dm/api/v2/match') {
      console.log(JSON.parse(body.toString()).fileName)
      return reply({matches:[{episodeId:101,episodeTitle:'本地测试'}]})
    }
    if (path === '/dm/api/v2/search/episodes') return reply({success:true,errorCode:0,animes:[
      {animeTitle:'星海漫游',episodes:[{episodeId:101,episodeTitle:'第1集'},{episodeId:102,episodeTitle:'第2集'}]}]})
    if (path.startsWith('/dm/api/v2/comment/')) {
      res.setHeader('Content-Type','text/xml')
      return res.end('<i>'+Array.from({length:375},(_,i)=>'<d p="'+(i*.32)+','+(i%12===0?5:1)+',25,'+
        (i%2?16777215:7533270)+'">'+replies[i%replies.length]+'</d>').join('')+'</i>')
    }
    if (!['/api/login','/api/server-config','/api/tvbox/config','/api/tvbox/categories','/login','/api/douban/recommends'].includes(path)) {
      const gate = await middleware(request)
      if (gate.status !== 200) { res.writeHead(gate.status); res.end(); return }
    }
    if (path === '/' || path === '/login') return res.end('<script>window.RUNTIME_CONFIG = {"DANMU_API_BASE_URL":"'+origin+'/dm"};</script>')
    if (path === '/api/douban' || path === '/api/douban/recommends') return reply({code:200,list:titles.map((title,i)=>({title, id:i+1, rate:'8.'+i, poster:origin+'/orbit.jpg'}))})
    const method = req.method as 'GET' | 'POST' | 'DELETE'
    const route = routes[path as keyof typeof routes] || account[path as keyof typeof account]?.[method]
    if (!route) { res.writeHead(404); res.end(); return }
    const result = await route(request)
    res.writeHead(result.status, Object.fromEntries(result.headers))
    if (result.body) for await (const part of result.body as any) res.write(part)
    res.end()
  } catch (err) { console.error(err); res.statusCode=500; res.end() }
}).listen(port, '127.0.0.1', () => console.log('ready'))
