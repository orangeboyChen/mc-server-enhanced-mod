const assert = require('node:assert/strict')
const { setTimeout: delay } = require('node:timers/promises')
const { createClient } = require('minecraft-protocol')

const [, , version, adminName, httpUrl, phase] = process.argv
const workerName = 'CiTaskWorker'
const clients = new Set()

function packet(client, event, match = () => true) {
    return new Promise((resolve, reject) => {
        const clean = () => {
            clearTimeout(timeout)
            client.off(event, received)
            client.off('end', ended)
        }
        const received = (value) => {
            if (!match(value)) return
            clean()
            resolve(value)
        }
        const ended = (reason) => {
            clean()
            reject(new Error(`Client disconnected waiting for ${event}: ${reason}`))
        }
        const timeout = setTimeout(() => {
            clean()
            reject(new Error(`Timed out waiting for ${event}`))
        }, 5000)
        client.on(event, received)
        if (event !== 'end') client.on('end', ended)
    })
}

async function connect(username) {
    const client = createClient({ host: '127.0.0.1', port: 25565, version, username, auth: 'offline' })
    clients.add(client)
    const messages = []
    client.on('ping', ({ id }) => client.write('pong', { id }))
    client.on('system_chat', (event) => messages.push(JSON.stringify(event.content)))
    client.on('error', (error) => console.error(username, error))
    client.once('end', () => clients.delete(client))
    await packet(client, 'position')
    return { client, messages }
}

async function waitForPlayerList(username, present) {
    for (let attempt = 0; attempt < 25; attempt++) {
        const result = await fetch(`${httpUrl}/players`, { signal: AbortSignal.timeout(2000) })
        const { players } = await result.json()
        if (players.includes(username) === present) return
        await delay(100)
    }
    assert.fail(`Server player list did not reflect ${username} present=${present}`)
}

async function disconnect({ client }) {
    const ended = packet(client, 'end')
    client.end()
    await ended
}

async function command({ client, messages }, input, expected) {
    const first = messages.length
    const response = packet(client, 'system_chat', ({ content }) => {
        const text = JSON.stringify(content)
        return expected instanceof RegExp ? expected.test(text) : text.includes(expected)
    })
    client.chat(input)
    try {
        return JSON.stringify((await response).content)
    } catch (error) {
        throw new Error(`${input} did not return ${expected}. Received: ${messages.slice(first).join('\n')}`, { cause: error })
    }
}

async function message({ client, messages }, expected) {
    return messages.find((text) => text.includes(expected))
        ?? JSON.stringify((await packet(client, 'system_chat', ({ content }) => JSON.stringify(content).includes(expected))).content)
}

async function suggestions({ client }, input) {
    const response = packet(client, 'tab_complete', ({ transactionId }) => transactionId === 31)
    client.write('tab_complete', { transactionId: 31, text: input })
    return (await response).matches.map(({ match }) => match)
}

async function api(action, status = 200) {
    const response = await fetch(`${httpUrl}/tasks/api`, {
        ...(action ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(action) } : {}),
        signal: AbortSignal.timeout(3000),
    })
    const data = await response.json()
    assert.equal(response.status, status, JSON.stringify(data))
    return data
}

function assignees(snapshot, id) {
    return snapshot.tasks.find((task) => task.id === id).assignees.map(({ name }) => name).sort()
}

async function beforeRestart() {
    const page = await fetch(`${httpUrl}/tasks`)
    assert.equal(page.status, 200)
    assert.match(await page.text(), /Minecraft 任务板/)
    const script = await fetch(`${httpUrl}/tasks/board.js`)
    assert.equal(script.status, 200)
    assert.match(await script.text(), /\/tasks\/api/)

    let worker = await connect(workerName)
    await disconnect(worker)
    await waitForPlayerList(workerName, false)
    const admin = await connect(adminName)

    const { groups } = await api({ type: 'saveGroup', title: 'Build projects' })
    const groupId = groups[0].id
    await command(admin, '/task create North gate', '已创建')
    await command(admin, `/task group move 1 ${groupId}`, '已移入任务组')
    await command(admin, '/task subtask 1 West wall', '已创建子任务')
    await api({ type: 'saveTask', parentId: 1, title: 'East wall', description: 'Build at spawn' })
    await command(admin, `/task assign 2 @${workerName} @${workerName}`, '已更新分配')
    assert.deepEqual(assignees(await api(), 2), [workerName])
    const mixed = await suggestions(admin, `/task assign 2 ${adminName} @CiTaskW`)
    assert.ok(mixed.includes(`@${workerName}`), JSON.stringify(mixed))
    const vanilla = await suggestions(admin, '/task assign 2 @')
    assert.ok(vanilla.includes('@a'), JSON.stringify(vanilla))
    assert.match((await api({ type: 'remindTask', id: 2 }, 400)).error, /离线/)

    worker = await connect(workerName)
    const login = await message(worker, '上线提醒')
    assert.match(login, /West wall/)
    assert.match(login, /run_command/)
    assert.match(login, /\/task mine/)
    await command(worker, '/task create Forbidden', 'command.unknown.argument')
    await command(worker, '/task done 3', '只有任务负责人或管理员')
    await command(admin, `/task assign 2 @a ${workerName}`, '已更新分配')
    assert.deepEqual(assignees(await api(), 2), [adminName, workerName].sort())
    await command(admin, '/team add builders', 'commands.team.add.success')
    await command(admin, `/team join builders ${workerName}`, 'commands.team.join.success')
    await command(admin, `/task assign 3 @a[team=builders] @${adminName}`, '已更新分配')
    assert.deepEqual(assignees(await api(), 3), [adminName, workerName].sort())
    await command(admin, '/task assign 3 @a[team=none]', '没有匹配到在线玩家')
    await api({ type: 'unassign', id: 3, targets: adminName })
    await command(admin, `/task assign 3 ${adminName} @MissingPlayer`, '找不到玩家')
    assert.deepEqual(assignees(await api(), 3), [workerName])

    const mine = await command(worker, '/task mine', '我的任务')
    assert.match(mine, /run_command/)
    assert.match(mine, /\/task show 2/)
    await command(admin, '/task remind task 2', '已催办 2 位负责人')
    await message(worker, '任务催办')
    await command(admin, `/task remind player @${workerName}`, '已催办')
    await command(admin, '/task done 1', '进度由子任务决定')
    await command(worker, '/task done 2', '任务已完成')
    assert.equal((await api()).tasks.find((task) => task.id === 1).status, 'IN_PROGRESS')
    await command(worker, '/task done 3', '任务已完成')
    assert.equal((await api()).tasks.find((task) => task.id === 1).status, 'DONE')
    await api({ type: 'status', id: 3, status: 'TODO' })
    assert.equal((await api()).tasks.find((task) => task.id === 1).status, 'IN_PROGRESS')
    await command(admin, '/task delete 1', '有 2 个子任务')

    const created = await api({ type: 'saveTask', title: 'Temporary' })
    const temporary = created.tasks.find((task) => task.title === 'Temporary').id
    await api({ type: 'saveTask', title: 'Temporary subtask', parentId: temporary })
    await command(admin, `/task delete ${temporary} recursive`, '已删除 2 项任务')
    const disjoint = await api({ type: 'saveGroup', title: 'Throwaway group' })
    const throwawayGroup = disjoint.groups.find((group) => group.title === 'Throwaway group').id
    await api({ type: 'saveTask', title: 'Group deletion check', groupId: throwawayGroup })
    await api({ type: 'deleteGroup', id: throwawayGroup }, 400)
    const saved = await api({ type: 'deleteGroup', id: throwawayGroup, recursive: true })
    assert.deepEqual(saved.tasks.map((task) => task.id), [1, 2, 3])
    console.log('Task board passed game and HTTP management, assignments, private reminders, and completion rules.')
}

async function afterRestart() {
    const snapshot = await api()
    assert.deepEqual(snapshot.groups.map(({ title }) => title), ['Build projects'])
    assert.deepEqual(snapshot.tasks.map(({ id, status }) => [id, status]), [[1, 'IN_PROGRESS'], [2, 'DONE'], [3, 'TODO']])
    assert.deepEqual(assignees(snapshot, 3), [workerName])
    const worker = await connect(workerName)
    const login = await message(worker, '上线提醒')
    assert.match(login, /East wall/)
    assert.doesNotMatch(login, /West wall/)
    const created = await api({ type: 'saveTask', title: 'After restart' })
    assert.ok(created.tasks.find((task) => task.title === 'After restart').id > 6)
    console.log('Task groups, assignees, task progress, reminders, and ID allocation survived restart.')
}

const test = phase === 'after-restart' ? afterRestart : beforeRestart
test().catch((error) => {
    console.error(error)
    process.exitCode = 1
}).finally(() => {
    for (const client of clients) client.end()
})
