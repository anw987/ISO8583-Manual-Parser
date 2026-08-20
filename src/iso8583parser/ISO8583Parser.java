package iso8583parser;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ISO8583Parser {

    // 1. Thread Pool to handle 50 concurrent k6 VUs without dropping connections
    private static final ExecutorService threadPool = Executors.newFixedThreadPool(50);

    public static void main(String[] args) {
        int port = 5000;
        try (ServerSocket serverSocket = new ServerSocket(port, 1000)) {
            System.out.println("Listening for 2-byte header ISO8583 traffic on port " + port + "...");
            while (true) {
                Socket clientSocket = serverSocket.accept();
                // Hand the connection off to a worker thread immediately
                threadPool.submit(() -> handleConnection(clientSocket));
            }
        } catch (Exception e) {
            System.err.println("Fatal Server Error: " + e.getMessage());
        }
    }

    private static void handleConnection(Socket clientSocket) {
        try (Socket socket = clientSocket;
             DataInputStream in = new DataInputStream(socket.getInputStream());
             DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {

            // Keep reading messages as long as the socket is open
            while (!socket.isClosed()) {
                int messageLength;
                try {
                    messageLength = in.readUnsignedShort();
                } catch (java.io.EOFException e) {
                    // This is perfectly normal. k6 closed the connection when it finished 100 iterations.
                    break; 
                }

                if (messageLength > 0 && messageLength < 4096) { 
                    byte[] buffer = new byte[messageLength];
                    in.readFully(buffer); 

                    byte[] responseMessage = process0800AndBuild0810(buffer);

                    // Combined single-packet write (from our earlier optimization)
                    byte[] fullResponse = new byte[2 + responseMessage.length];
                    fullResponse[0] = (byte) (responseMessage.length >> 8);
                    fullResponse[1] = (byte) (responseMessage.length);
                    System.arraycopy(responseMessage, 0, fullResponse, 2, responseMessage.length);

                    out.write(fullResponse);
                    out.flush();
                }
            }
        } catch (Exception e) {
            System.err.println("Transaction dropped: " + e.getMessage());
        }
    }
    
    private static byte[] process0800AndBuild0810(byte[] rawMessage) {
        int cursor = 0;

        String mti = safeRead(rawMessage, cursor, 4, "MTI");
        cursor += 4;
        if (!"0800".equals(mti)) throw new IllegalArgumentException("Expected 0800, got: " + mti);

        String primaryBitmap = safeRead(rawMessage, cursor, 16, "Primary Bitmap");
        cursor += 16;

        // 2. Safely check if Secondary Bitmap exists (Bit 1 is active if first hex char >= 8)
        String secondaryBitmap = "";
        if (primaryBitmap.charAt(0) >= '8') {
            secondaryBitmap = safeRead(rawMessage, cursor, 16, "Secondary Bitmap");
            cursor += 16;
        }

        String de7 = safeRead(rawMessage, cursor, 10, "DE7");
        cursor += 10;
        String de11 = safeRead(rawMessage, cursor, 6, "DE11");
        cursor += 6;
        String de15 = safeRead(rawMessage, cursor, 4, "DE15");
        cursor += 4;

        String de48LenStr = safeRead(rawMessage, cursor, 3, "DE48 Length");
        cursor += 3;
        
        int de48Len;
        try {
            de48Len = Integer.parseInt(de48LenStr);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("DE48 length is not numeric: " + de48LenStr);
        }

        String de48 = safeRead(rawMessage, cursor, de48Len, "DE48");
        cursor += de48Len;

        String de70 = safeRead(rawMessage, cursor, 3, "DE70");

        StringBuilder response = new StringBuilder();
        response.append("0810");
        response.append("8220020000000000"); // Activates bit 39
        response.append(secondaryBitmap);    
        response.append(de7).append(de11).append(de15);
        response.append("00"); // DE 39 Success
        response.append(String.format("%03d", de48Len)).append(de48);
        response.append(de70);

        return response.toString().getBytes(StandardCharsets.US_ASCII);
    }

    // 3. Helper to prevent cryptic out-of-bounds errors and tell you exactly what failed
    private static String safeRead(byte[] data, int offset, int length, String fieldName) {
        if (offset + length > data.length) {
            throw new IllegalArgumentException(
                "Payload too short for " + fieldName + ". Needs " + length + 
                " bytes at offset " + offset + ", but total length is " + data.length
            );
        }
        return new String(data, offset, length, StandardCharsets.US_ASCII);
    }
}