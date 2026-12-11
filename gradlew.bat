@echo off
setlocal
set "APP_HOME=%~dp0"
set "APP_BASE_NAME=%~n0"
set "CLASSPATH=%APP_HOME%\gradle\wrapper\gradle-wrapper.jar"

if /I "%~1"=="port" goto parse_port
if /I "%~1"=="createPortModule" goto parse_module
goto normal_run

:parse_port
set "PORT_ARGS="
shift
:port_loop
if "%~1"=="" goto port_run
if /I "%~1"=="--from" (
  set "PORT_FROM=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--to" (
  set "PORT_TO=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--project" (
  set "PORT_PROJECT=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--output" (
  set "PORT_OUTPUT=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--mapping-provider" (
  set "PORT_PROVIDER=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--mapping-url" (
  set "PORT_MAPPING_URL=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--apply" (
  set "PORT_APPLY=true"
  shift
  goto port_loop
)
if /I "%~1"=="--fetch-mappings" (
  set "PORT_FETCH=true"
  shift
  goto port_loop
)
if /I "%~1"=="--help" (
  set "PORT_HELP=true"
  shift
  goto port_loop
)
if /I "%~1"=="-h" (
  set "PORT_HELP=true"
  shift
  goto port_loop
)
if /I "%~1"=="--dry-run" (
  shift
  goto port_loop
)
echo Unknown port option: %~1 1>&2
exit /b 2

:port_run
if not "%PORT_FROM%"=="" set "PORT_ARGS=%PORT_ARGS% -Pfrom=%PORT_FROM%"
if not "%PORT_TO%"=="" set "PORT_ARGS=%PORT_ARGS% -Pto=%PORT_TO%"
if not "%PORT_PROJECT%"=="" set "PORT_ARGS=%PORT_ARGS% "-PprojectPath=%PORT_PROJECT%""
if not "%PORT_OUTPUT%"=="" set "PORT_ARGS=%PORT_ARGS% "-Poutput=%PORT_OUTPUT%""
if not "%PORT_PROVIDER%"=="" set "PORT_ARGS=%PORT_ARGS% -PmappingProvider=%PORT_PROVIDER%"
if not "%PORT_MAPPING_URL%"=="" set "PORT_ARGS=%PORT_ARGS% "-PmappingUrl=%PORT_MAPPING_URL%""
if not "%PORT_APPLY%"=="" set "PORT_ARGS=%PORT_ARGS% -Papply=true"
if not "%PORT_FETCH%"=="" set "PORT_ARGS=%PORT_ARGS% -PfetchMappings=true"
if not "%PORT_HELP%"=="" set "PORT_ARGS=%PORT_ARGS% -Phelp=true"
java %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain port %PORT_ARGS%
exit /b %ERRORLEVEL%

:parse_module
set "MODULE_FROM="
set "MODULE_TO="
shift
:module_loop
if "%~1"=="" goto module_run
if /I "%~1"=="--from" (
  set "MODULE_FROM=%~2"
  shift
  shift
  goto module_loop
)
if /I "%~1"=="--to" (
  set "MODULE_TO=%~2"
  shift
  shift
  goto module_loop
)
echo Unknown createPortModule option: %~1 1>&2
exit /b 2
:module_run
java %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain createPortModule "-Pfrom=%MODULE_FROM%" "-Pto=%MODULE_TO%"
exit /b %ERRORLEVEL%

:normal_run
java %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain %*
exit /b %ERRORLEVEL%
