@echo off
REM Start all WarpExchange dependencies and services.
REM MySQL is the Windows system service "mysql" on port 3306 (auto-start), so it is not started here.
cd /d %~dp0

set "JAVA_HOME=C:\Users\W000709\AppData\Local\MicrosoftJDK25\PFiles64\Microsoft\jdk-25.0.4.101-hotspot"
set "PATH=D:\apache-maven-3.9.16\bin;%JAVA_HOME%\bin;%PATH%"
set "KAFKA_HEAP_OPTS=-Xmx1G -Xms1G"

start "redis" D:\redis\RedisService.exe -c D:\redis\redis.conf
start "kafka" D:\kafka-4.4\bin\windows\kafka-server-start.bat D:\kafka-4.4\config\server.properties
timeout /t 8 /nobreak >nul

start "sequencer" cmd /k mvn -pl sequencer spring-boot:run
start "engine" cmd /k mvn -pl trading-engine spring-boot:run
start "api" cmd /k mvn -pl api spring-boot:run
start "quotation" cmd /k mvn -pl quotation spring-boot:run
start "push" cmd /k mvn -pl push spring-boot:run
start "ui" cmd /k mvn -pl ui spring-boot:run
