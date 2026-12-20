import { createClient, type Client } from 'minecraft-protocol'

interface Packets {
    end: string
    position: unknown
    system_chat: { content: unknown }
    tab_complete: { transactionId: number; matches: { match: string }[] }
}

export interface TestPlayer {
    client: Client
    messages: string[]
}

export function packet<Event extends keyof Packets>(
    client: Client,
    event: Event,
    match: (value: Packets[Event]) => boolean = () => true,
): Promise<Packets[Event]> {
    return new Promise((resolve, reject) => {
        const clean = () => {
            clearTimeout(timeout)
            client.off(event, received)
            client.off('end', ended)
        }
        const received = (value: Packets[Event]) => {
            if (!match(value)) return
            clean()
            resolve(value)
        }
        const ended = (reason: string) => {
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

export async function connect(version: string, username: string): Promise<TestPlayer> {
    const client = createClient({ host: '127.0.0.1', port: 25565, version, username, auth: 'offline' })
    const messages: string[] = []
    // NeoForge waits for a configuration pong before continuing a vanilla login.
    client.on('ping', ({ id }: { id: number }) => client.write('pong', { id }))
    client.on('system_chat', ({ content }: Packets['system_chat']) => {
        messages.push(JSON.stringify(content))
    })
    client.on('error', (error) => console.error(username, error))
    try {
        await packet(client, 'position')
        return { client, messages }
    } catch (error) {
        client.end()
        throw error
    }
}

export async function disconnect({ client }: TestPlayer): Promise<void> {
    const ended = packet(client, 'end')
    client.end()
    await ended
}

export async function command({ client, messages }: TestPlayer, input: string, expected: string): Promise<string> {
    const first = messages.length
    const response = packet(client, 'system_chat', ({ content }) => JSON.stringify(content).includes(expected))
    client.chat(input)
    try {
        return JSON.stringify((await response).content)
    } catch (error) {
        throw new Error(`${input} did not return ${expected}. Received: ${messages.slice(first).join('\n')}`, { cause: error })
    }
}
