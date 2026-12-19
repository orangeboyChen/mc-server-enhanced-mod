const { createClient } = require('minecraft-protocol')

const [, , version, username] = process.argv
const client = createClient({
    host: '127.0.0.1',
    port: 25565,
    version,
    username,
    auth: 'offline',
})

let enteredWorld = false
client.once('position', () => {
    enteredWorld = true
    console.log(`${username} received its first in-game position.`)
    client.end()
})
client.on('error', (error) => {
    console.error(error)
    process.exitCode = 1
    client.end()
})
client.once('end', (reason) => {
    if (!enteredWorld) {
        console.error(`${username} disconnected before entering the world: ${reason}`)
        process.exitCode = 1
    }
})
