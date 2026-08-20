import { Socket } from 'k6/x/tcp';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

// 1. Initialize the custom counter
const tpsCounter = new Counter('true_tps');

export const options = {
    vus: 100,
    duration: '10s',
};

const message = "08008220000000000000040000000000000008131257251234560813011CONFIG_DATA001";
const messageLength = 73; 

const header = new Uint8Array(2);
header[0] = (messageLength >> 8) & 0xFF; 
header[1] = messageLength & 0xFF;        

const payload = new Uint8Array(messageLength);
for (let i = 0; i < messageLength; i++) {
    payload[i] = message.charCodeAt(i);
}

const fullMessage = new Uint8Array(2 + messageLength);
fullMessage.set(header, 0);
fullMessage.set(payload, 2);

export default async function () {
    const socket = new Socket();
    
    let buffer = new Uint8Array(0);
    let resolveCurrentMessage = null;
    let rejectCurrentMessage = null;

    socket.on('data', (data) => {
        const chunk = new Uint8Array(data);
        const newBuffer = new Uint8Array(buffer.length + chunk.length);
        newBuffer.set(buffer, 0);
        newBuffer.set(chunk, buffer.length);
        buffer = newBuffer;

        if (buffer.length >= 2) {
            const expectedPayloadLength = (buffer[0] << 8) | buffer[1];
            const totalBytesNeeded = 2 + expectedPayloadLength;

            if (buffer.length >= totalBytesNeeded) {
                const fullResponse = buffer.slice(0, totalBytesNeeded);
                buffer = buffer.slice(totalBytesNeeded); 
                
                if (resolveCurrentMessage) {
                    resolveCurrentMessage(fullResponse);
                    resolveCurrentMessage = null;
                }
            }
        }
    });

    socket.on('error', (err) => {
        if (rejectCurrentMessage) rejectCurrentMessage(err);
    });

    try {
        await socket.connect({ host: '127.0.0.1', port: 5000 });

	for (let i = 0; i < 1000000; i++) {
            
            const responsePromise = new Promise((resolve, reject) => {
                resolveCurrentMessage = resolve;
                rejectCurrentMessage = reject;
            });

            await socket.write(fullMessage.buffer);
            const responseBuffer = await responsePromise;

            // 2. Tell k6 we completed one actual transaction
            tpsCounter.add(1);

            check(responseBuffer, {
                'response received': (r) => r && r.length > 0,
                'is 0810 response': (r) => {
                    if (!r || r.length < 6) return false;
                    const mti = String.fromCharCode(r[2], r[3], r[4], r[5]);
                    return mti === '0810';
                },
                'is approved (DE39=00)': (r) => {
                    if (!r || r.length < 60) return false;
                    const respCode = String.fromCharCode(r[58], r[59]);
                    return respCode === '00';
                }
            });
        }
    } catch (err) {
        // Silently catch so k6 doesn't clutter console on timeouts
    } finally {
        socket.destroy();
    }
}