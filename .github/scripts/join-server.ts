import assert from 'node:assert/strict'
import { command, connect, disconnect } from './minecraft-client'

const [, , version, username, httpUrl] = Bun.argv
const player = await connect(version, username)

try {
    console.log(`${username} received its first in-game position.`)
    const response = await fetch(`${httpUrl}/players`, { signal: AbortSignal.timeout(2000) })
    assert.equal(response.status, 200)
    assert.deepEqual(await response.json(), { count: 1, players: [username] })
    console.log('The player endpoint reported the connected player.')

    for (const scope of ['public', 'private']) {
        const key = `ci_${scope}`
        await command(player, `/location set ${scope} ${key} 10 64 -20`, `[${key}] = (10, 64, -20)`)
        await command(player, `/location get ${key}`, `[${key}] = (10, 64, -20)`)
        await command(player, `/location remove ${scope} ${key}`, `已删除${scope === 'public' ? '公共' : '私有'}位置 [${key}]`)
        await command(player, `/location get ${key}`, `未找到位置: ${key}`)
    }
    console.log('The player created, retrieved, and removed public and private locations.')
    await command(player, '/kill', 'commands.kill.success.single')
} finally {
    await disconnect(player)
}
