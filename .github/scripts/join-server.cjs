const assert = require('node:assert/strict')
const { createClient } = require('minecraft-protocol')

const [, , version, username, httpUrl] = process.argv
const client = createClient({
    host: '127.0.0.1',
    port: 25565,
    version,
    username,
    auth: 'offline',
})

// NeoForge waits for a configuration pong before continuing a vanilla login.
client.on('ping', ({ id }) => client.write('pong', { id }))

const runCommand = (command, expected) => new Promise((resolve, reject) => {
    const onMessage = ({ content }) => {
        if (!JSON.stringify(content).includes(expected)) return
        clearTimeout(timer)
        client.off('system_chat', onMessage)
        resolve()
    }
    const timer = setTimeout(() => {
        client.off('system_chat', onMessage)
        reject(new Error(`No response matching "${expected}" for ${command}`))
    }, 5000)
    client.on('system_chat', onMessage)
    client.chat(command)
})

let passed = false
client.once('position', async () => {
    try {
        console.log(`${username} received its first in-game position.`)
        const response = await fetch(`${httpUrl}/players`, { signal: AbortSignal.timeout(2000) })
        assert.equal(response.status, 200)
        assert.deepEqual(await response.json(), { count: 1, players: [username] })
        console.log('The player endpoint reported the connected player.')

        for (const scope of ['public', 'private']) {
            const key = `ci_${scope}`
            await runCommand(`/location set ${scope} ${key} 10 64 -20`, `[${key}] = (10, 64, -20)`)
            await runCommand(`/location get ${key}`, `[${key}] = (10, 64, -20)`)
            await runCommand(`/location remove ${scope} ${key}`, `已删除${scope === 'public' ? '公共' : '私有'}位置 [${key}]`)
            await runCommand(`/location get ${key}`, `未找到位置: ${key}`)
        }
        console.log('The player created, retrieved, and removed public and private locations.')
        await runCommand('/kill', 'commands.kill.success.single')
        passed = true
    } catch (error) {
        console.error(error)
        process.exitCode = 1
    } finally {
        client.end()
    }
})

client.on('error', (error) => {
    console.error(error)
    process.exitCode = 1
    client.end()
})
client.once('end', (reason) => {
    if (!passed) {
        console.error(`${username} disconnected before the checks finished: ${reason}`)
        process.exitCode = 1
    }
})
