@echo off
set "JAVA_HOME=C:\Program Files\Eclipse Adoptium\jdk-17.0.19.10-hotspot"
set "PATH=%JAVA_HOME%\bin;%PATH%"

echo ========================================================
echo   TaskFlow - Dynamic Task Assignment ^& Scheduling Engine
echo   Starting Spring Boot Server on http://localhost:8080
echo ========================================================
echo Java Home: %JAVA_HOME%
java -version

cd /d "D:\MINI PROJECT\TaskAssignmentSchedulingEngine\backend"
"C:\Program Files (x86)\apache-maven-3.10.0\bin\mvn.cmd" spring-boot:run
pause
