# ISO8583 Manual Parser



In this project, TCP socket server is opened to receive ISO8583 with MTI 0800 and reply it with successful response code. The message is parsed manually bit by bit, using strict length for each bit. K6 local stress test resulting in 14K-16K TPS as seen in image below.


<img src="k6.result.png" alt="Stresstest Result" width="1200">





