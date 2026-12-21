import assert from 'node:assert/strict'
import { command, connect, disconnect, packet, type TestPlayer } from './minecraft-client'

const [, , version, adminName, httpUrl, phase] = Bun.argv
const workerName = 'CiTaskWorker'
const cachedPlayer = { id: '00000000-0000-4000-8000-000000000002', name: 'CiCachedPlayer', online: false }
const players = new Set<TestPlayer>()

interface Task {
    id: number
    parentId: number | null
    groupId: number | null
    title: string
    description: string
    status: string
    assignees: { id: string; name: string; online: boolean }[]
}

interface Snapshot {
    groups: { id: number; title: string }[]
    tasks: Task[]
    players: Task['assignees']
}

async function connectPlayer(username: string): Promise<TestPlayer> {
    const player = await connect(version, username)
    players.add(player)
    player.client.once('end', () => { players.delete(player) })
    return player
}

async function waitForPlayerList(username: string, present: boolean) {
    for (let attempt = 0; attempt < 25; attempt++) {
        const result = await fetch(`${httpUrl}/players`, { signal: AbortSignal.timeout(2000) })
        const { players } = await result.json() as { players: string[] }
        if (players.includes(username) === present) return
        await Bun.sleep(100)
    }
    assert.fail(`Server player list did not reflect ${username} present=${present}`)
}

async function message({ client, messages }: TestPlayer, expected: string) {
    return messages.find((text) => text.includes(expected))
        ?? JSON.stringify((await packet(client, 'system_chat', ({ content }) => JSON.stringify(content).includes(expected))).content)
}

async function suggestions({ client }: TestPlayer, input: string) {
    const response = packet(client, 'tab_complete', ({ transactionId }) => transactionId === 31)
    client.write('tab_complete', { transactionId: 31, text: input })
    return (await response).matches.map(({ match }) => match)
}

async function request(action: Record<string, unknown> | undefined, status: number) {
    const response = await fetch(`${httpUrl}/tasks/api`, {
        ...(action ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(action) } : {}),
        signal: AbortSignal.timeout(3000),
    })
    const data = await response.json()
    assert.equal(response.status, status, JSON.stringify(data))
    return data
}

async function api(action?: Record<string, unknown>): Promise<Snapshot> {
    return await request(action, 200) as Snapshot
}

async function apiError(action: Record<string, unknown>, status: number): Promise<string> {
    const error = await request(action, status) as { error: string }
    return error.error
}

function findTask(snapshot: Snapshot, predicate: (task: Task) => boolean): Task {
    const task = snapshot.tasks.find(predicate)
    assert.ok(task, 'Expected task in the snapshot')
    return task
}

function assignees(snapshot: Snapshot, id: number) {
    return findTask(snapshot, (task) => task.id === id).assignees.map(({ name }) => name).sort()
}

interface ChatCompound {
    text?: { value: string }
    ''?: { value: string }
    extra?: { value: { type: 'string'; value: string[] } | { type: 'compound'; value: ChatCompound[] } }
}

function chatText(encoded: string): string {
    const render = (data: ChatCompound): string => {
        const text = data.text?.value ?? data['']?.value ?? ''
        const children = data.extra?.value
        if (!children) return text
        return text + (children.type === 'string' ? children.value : children.value.map(render)).join('')
    }
    return render((JSON.parse(encoded) as { value: ChatCompound }).value)
}

async function expectTaskNotice(player: TestPlayer, prefix: string, title: string, id: number) {
    const { content } = await packet(player.client, 'system_chat', ({ content }) => JSON.stringify(content).includes(prefix))
    const notice = JSON.stringify(content)
    assert.ok(notice.includes(`/task show ${id}`))
    assert.match(notice, /run_command/)
    assert.match(notice, /"aqua"/)
    assert.equal(chatText(notice), `${prefix}${title}。[点击查看]\n蓝色文字可点击`)
}

async function beforeRestart() {
    const page = await fetch(`${httpUrl}/tasks`)
    assert.equal(page.status, 200)
    assert.match(await page.text(), /Minecraft 任务板/)
    const script = await fetch(`${httpUrl}/tasks/board.js`)
    assert.equal(script.status, 200)
    assert.match(await script.text(), /\/tasks\/api/)
    assert.deepEqual((await api()).players.filter(({ name }) => name === cachedPlayer.name), [cachedPlayer])

    let worker = await connectPlayer(workerName)
    await disconnect(worker)
    await waitForPlayerList(workerName, false)
    const admin = await connectPlayer(adminName)

    const { groups } = await api({ type: 'saveGroup', title: 'Build projects' })
    const groupId = groups[0].id
    await command(admin, '/task create North gate', '已创建')
    await command(admin, `/task group move 1 ${groupId}`, '已移入任务组')
    await command(admin, '/task subtask 1 West wall', '已创建子任务')
    await api({ type: 'saveTask', parentId: 1, title: 'East wall', description: 'Build at spawn' })
    // This fits the HTTP body limit but exceeds NBT's modified UTF-8 string limit.
    const tooLongForNbt = '😀'.repeat(11_000)
    assert.match(await apiError({ type: 'saveGroup', title: tooLongForNbt }, 400), /存档的文本长度上限/)
    assert.match(await apiError({ type: 'saveTask', id: 3, title: 'East wall', description: tooLongForNbt }, 400), /存档的文本长度上限/)
    assert.equal(findTask(await api(), (task) => task.id === 3).description, 'Build at spawn')
    await command(admin, `/task assign 2 @${workerName} @${workerName}`, '已更新分配')
    assert.deepEqual(assignees(await api(), 2), [workerName])
    const mixed = await suggestions(admin, `/task assign 2 ${adminName} @CiTaskW`)
    assert.ok(mixed.includes(`@${workerName}`), JSON.stringify(mixed))
    const vanilla = await suggestions(admin, '/task assign 2 @')
    assert.ok(vanilla.includes('@a'), JSON.stringify(vanilla))
    assert.match(await apiError({ type: 'remindTask', id: 2 }, 400), /离线/)

    worker = await connectPlayer(workerName)
    const login = await message(worker, '上线提醒')
    assert.match(login, /West wall/)
    assert.match(login, /run_command/)
    assert.match(login, /\/task mine/)
    assert.match(chatText(login), /蓝色文字可点击/)
    const tree = await command(worker, '/task', '全服任务 [未完成]')
    assert.match(chatText(tree), /蓝色文字可点击/)
    assert.match(chatText(tree), /Build projects\n└─ \[ \] \[#1\] North gate \[0\/2\] \[未分配\]/)
    assert.match(chatText(tree), /   ├─ \[ \] \[#2\] West wall @CiTaskWorker\n   └─ \[ \] \[#3\] East wall \[未分配\]/)
    assert.match(tree, new RegExp(`/task group show ${groupId} open`))
    const singleGroup = await command(admin, `/task group show ${groupId} all`, '任务组 [全部]')
    assert.match(singleGroup, /Build projects.*North gate.*West wall.*East wall/)
    const detail = await command(admin, '/task show 1', '子任务')
    assert.match(chatText(detail), /├─ .*West wall.*\n└─ .*East wall/)
    const assignedTree = await command(worker, '/task mine', '我的任务 [未完成]')
    assert.match(chatText(assignedTree), /Build projects\n.*North gate.*上级.*\n   └─ .*West wall/)
    assert.doesNotMatch(assignedTree, /East wall/)
    await command(worker, '/task create Forbidden', 'command.unknown.argument')
    await command(worker, '/task done 3', '只有任务负责人或管理员')
    await command(admin, `/task assign 2 @a ${workerName}`, '已更新分配')
    assert.deepEqual(assignees(await api(), 2), [adminName, workerName].sort())
    await command(admin, '/team add builders', 'commands.team.add.success')
    await command(admin, `/team join builders ${workerName}`, 'commands.team.join.success')
    await Promise.all([
        expectTaskNotice(worker, `${adminName}给你分配了一项任务：`, 'East wall', 3),
        command(admin, `/task assign 3 @a[team=builders] @${adminName}`, '已更新分配'),
    ])
    assert.deepEqual(assignees(await api(), 3), [adminName, workerName].sort())
    await command(admin, '/task assign 3 @a[team=none]', '没有匹配到在线玩家')
    await Promise.all([
        expectTaskNotice(admin, '网页管理员取消了你的一项任务分配：', 'East wall', 3),
        api({ type: 'unassign', id: 3, targets: adminName }),
    ])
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
    assert.equal(findTask(await api(), (task) => task.id === 1).status, 'TODO')
    const doneTree = await command(worker, '/task list done', '全服任务 [已完成]')
    assert.match(chatText(doneTree), /Build projects\n.*\[ \] .*North gate.*\[1\/2\].*上级.*\n.*\[x\] .*West wall/)
    assert.doesNotMatch(doneTree, /East wall/)
    await command(worker, '/task done 3', '任务已完成')
    assert.equal(findTask(await api(), (task) => task.id === 1).status, 'DONE')
    await api({ type: 'status', id: 3, status: 'TODO' })
    assert.equal(findTask(await api(), (task) => task.id === 1).status, 'TODO')
    await command(admin, '/task delete 1', '有 2 个子任务')

    const created = await api({ type: 'saveTask', title: 'Temporary' })
    const temporary = findTask(created, (task) => task.title === 'Temporary').id
    const ungroupedTree = await command(admin, '/task list all', '全服任务 [全部]')
    assert.match(chatText(ungroupedTree), /Build projects.*未分组\n└─ .*Temporary/s)
    const assignedOffline = await api({ type: 'assign', id: temporary, targets: `@${cachedPlayer.name}` })
    assert.deepEqual(findTask(assignedOffline, (task) => task.id === temporary).assignees, [cachedPlayer])
    const rejoined = await connectPlayer(cachedPlayer.name)
    const afterLogin = await api()
    const currentProfile = afterLogin.players.find(({ name }) => name === cachedPlayer.name)
    assert.ok(currentProfile?.online)
    assert.notEqual(currentProfile.id, cachedPlayer.id)
    assert.deepEqual(findTask(afterLogin, (task) => task.id === temporary).assignees, [cachedPlayer])
    const detailWithHistoricalName = await command(admin, `/task show ${temporary}`, '负责人')
    assert.ok(chatText(detailWithHistoricalName).includes(`负责人 @${cachedPlayer.name}`))
    await api({ type: 'unassign', id: temporary, assigneeId: cachedPlayer.id })
    await Promise.all([
        expectTaskNotice(rejoined, '网页管理员给你分配了一项任务：', 'Temporary', temporary),
        api({ type: 'assign', id: temporary, targets: `@${cachedPlayer.name}` }),
    ])
    await Promise.all([
        expectTaskNotice(rejoined, `${adminName}取消了你的一项任务分配：`, 'Temporary', temporary),
        command(admin, `/task unassign ${temporary}`, '已更新分配'),
    ])
    await disconnect(rejoined)
    await waitForPlayerList(cachedPlayer.name, false)
    const lowercase = await connectPlayer(workerName.toLowerCase())
    await command(admin, `/task assign ${temporary} @${workerName.toLowerCase()}`, '已更新分配')
    assert.deepEqual(assignees(await api(), temporary), [workerName.toLowerCase()])
    await disconnect(lowercase)
    await waitForPlayerList(workerName.toLowerCase(), false)
    await command(admin, `/task assign ${temporary} @${workerName.toUpperCase()}`, '请按原样输入大小写')
    await command(admin, `/task assign ${temporary} @${workerName}`, '已更新分配')
    assert.deepEqual(assignees(await api(), temporary), [workerName, workerName.toLowerCase()].sort())
    const longTitle = `开挖${'矿道'.repeat(25)}`
    await api({ type: 'saveTask', id: temporary, title: longTitle })
    const compact = await command(admin, '/task list all', '全服任务 [全部]')
    const compactLine = chatText(compact).split('\n').find((line) => line.includes('开挖'))
    assert.ok(compactLine)
    assert.match(compactLine, /开挖矿道.*….*@citaskworker \+1/)
    assert.ok(!compactLine.includes(longTitle))
    const columns = Array.from(compactLine, (character) => /^[\x00-\x7f…]$/.test(character) ? 1 : 2)
    assert.ok(columns.reduce((total, width) => total + width, 0) <= 48, compactLine)
    const full = await command(admin, `/task show ${temporary}`, '负责人')
    assert.ok(full.includes(longTitle))
    assert.ok(chatText(full).includes(`负责人 @${workerName.toLowerCase()} @${workerName}`))
    const withFirstChild = await api({ type: 'saveTask', title: 'First temporary subtask', parentId: temporary })
    const firstChild = findTask(withFirstChild, (task) => task.parentId === temporary).id
    await api({ type: 'status', id: firstChild, status: 'DONE' })
    const afterLeafDeletion = await api({ type: 'deleteTask', id: firstChild })
    assert.equal(findTask(afterLeafDeletion, (task) => task.id === temporary).status, 'TODO')
    await api({ type: 'saveTask', title: 'Temporary subtask', parentId: temporary })
    assert.match(await apiError({
        type: 'deleteTask', id: temporary, recursive: true, expectedTaskIds: [temporary, firstChild],
    }, 409), /删除范围已变化/)
    await command(admin, `/task delete ${temporary} recursive`, '已删除 2 项任务')
    const disjoint = await api({ type: 'saveGroup', title: 'Throwaway group' })
    const throwawayGroup = disjoint.groups[0].id
    const withGroupTask = await api({ type: 'saveTask', title: 'Build annex', groupId: throwawayGroup })
    const groupTask = findTask(withGroupTask, (task) => task.groupId === throwawayGroup).id
    const groupChildren: number[] = []
    for (let index = 1; index <= 8; index++) {
        const title = `Branch leaf ${index}`
        const withChild = await api({ type: 'saveTask', title, parentId: groupTask })
        groupChildren.push(findTask(withChild, (task) => task.parentId === groupTask && task.title === title).id)
    }
    const groupCommand = `/task group show ${throwawayGroup} all`
    const firstPage = await command(admin, groupCommand, '第 1 / 2 页')
    assert.match(firstPage, /Build annex.*Branch leaf 1.*Branch leaf 7/)
    assert.doesNotMatch(firstPage, /Branch leaf 8/)
    assert.ok(firstPage.includes(`${groupCommand} 2`))
    const secondPage = await command(admin, `${groupCommand} 2`, '第 2 / 2 页')
    assert.match(secondPage, /Throwaway group.*Build annex.*上级.*Branch leaf 8/)
    assert.doesNotMatch(secondPage, /Branch leaf 7/)
    assert.ok(secondPage.includes(`${groupCommand} 1`))
    await apiError({ type: 'deleteGroup', id: throwawayGroup }, 400)
    await apiError({ type: 'deleteGroup', id: throwawayGroup, recursive: true, expectedTaskIds: [groupTask] }, 409)
    const saved = await api({
        type: 'deleteGroup', id: throwawayGroup, recursive: true, expectedTaskIds: [groupTask, ...groupChildren],
    })
    assert.deepEqual(saved.tasks.map((task) => task.id), [1, 2, 3])
    console.log('Task board passed game and HTTP management, assignments, private reminders, and completion rules.')
}

async function afterRestart() {
    const snapshot = await api()
    assert.deepEqual(snapshot.groups.map(({ title }) => title), ['Build projects'])
    assert.deepEqual(snapshot.tasks.map(({ id, status }) => [id, status]), [[1, 'TODO'], [2, 'DONE'], [3, 'TODO']])
    assert.equal(findTask(snapshot, (task) => task.id === 3).description, 'Build at spawn')
    assert.deepEqual(assignees(snapshot, 3), [workerName])
    const worker = await connectPlayer(workerName)
    const login = await message(worker, '上线提醒')
    assert.match(login, /East wall/)
    assert.doesNotMatch(login, /West wall/)
    const created = await api({ type: 'saveTask', title: 'After restart' })
    assert.ok(findTask(created, (task) => task.title === 'After restart').id > 6)
    console.log('Task groups, assignees, task progress, reminders, and ID allocation survived restart.')
}

try {
    if (phase === 'after-restart') await afterRestart()
    else await beforeRestart()
} finally {
    await Promise.all([...players].map(disconnect))
}
