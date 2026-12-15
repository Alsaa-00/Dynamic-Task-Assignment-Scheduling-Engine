$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.19.10-hotspot'
$env:Path = "$env:JAVA_HOME\bin;" + $env:Path

Write-Host "========================================================" -ForegroundColor Cyan
Write-Host "  TaskFlow - Operations & Dispatch Console" -ForegroundColor Green
Write-Host "  Starting Spring Boot Server on http://localhost:8080" -ForegroundColor Cyan
Write-Host "========================================================" -ForegroundColor Cyan

Set-Location "D:\MINI PROJECT\TaskAssignmentSchedulingEngine\backend"
& 'C:\Program Files (x86)\apache-maven-3.10.0\bin\mvn.cmd' spring-boot:run
