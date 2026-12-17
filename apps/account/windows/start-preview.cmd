@echo off
setlocal EnableExtensions DisableDelayedExpansion
cd /d "%~dp0..\..\.." || exit /b 1
if not exist "apps\account\pom.xml" exit /b 1

rem 只在当前进程中清除外部启动参数，演示模式强制使用内存数据库和本机测试信箱。
set "MAVEN_SKIP_RC=1"
for %%V in (JAVA_TOOL_OPTIONS _JAVA_OPTIONS JDK_JAVA_OPTIONS JAVA_OPTS MAVEN_OPTS MAVEN_ARGS CLASSPATH SPRING_APPLICATION_JSON) do set "%%V="
set "cache="
if exist "build\account-m2\" if exist "build\qianlimu-checks\maven.settings.xml" set "cache=-s build/qianlimu-checks/maven.settings.xml -Dmaven.repo.local=build/account-m2"

call mvn.cmd -o -B -ntp -q -f apps/account/pom.xml %cache% "-Dspring-boot.run.arguments=--local-preview" org.springframework.boot:spring-boot-maven-plugin:run
if errorlevel 1 (
    pause
    exit /b 1
)
endlocal
