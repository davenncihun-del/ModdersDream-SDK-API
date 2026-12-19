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
  if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
  set "PORT_FROM=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--to" (
  if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
  set "PORT_TO=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--from-namespace" (
  if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
  set "PORT_FROM_NS=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--to-namespace" (
  if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
  set "PORT_TO_NS=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--project" (
  if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
  set "PORT_PROJECT=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--output" (
  if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
  set "PORT_OUTPUT=%~2"
  shift
  shift
  goto port_loop
)
if /I "%~1"=="--apply" (
  set "PORT_APPLY=true"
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
  set "PORT_DRY_RUN=true"
  shift
  goto port_loop
)
set "CUR_ARG=%~1"
if "%CUR_ARG:~0,2%"=="-P" (
  echo(%~1| findstr /C:"=" >nul
  if errorlevel 1 (
    if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
    set "PORT_ARGS=%PORT_ARGS% "%~1=%~2""
    shift
    shift
  ) else (
    set "PORT_ARGS=%PORT_ARGS% "%~1""
    shift
  )
  goto port_loop
)
if /I "%~1"=="--info" ( set "PORT_ARGS=%PORT_ARGS% %~1" & shift & goto port_loop )
if /I "%~1"=="--debug" ( set "PORT_ARGS=%PORT_ARGS% %~1" & shift & goto port_loop )
if /I "%~1"=="--stacktrace" ( set "PORT_ARGS=%PORT_ARGS% %~1" & shift & goto port_loop )
if /I "%~1"=="--no-daemon" ( set "PORT_ARGS=%PORT_ARGS% %~1" & shift & goto port_loop )
if /I "%~1"=="--rerun-tasks" ( set "PORT_ARGS=%PORT_ARGS% %~1" & shift & goto port_loop )
if /I "%~1"=="--quiet" ( set "PORT_ARGS=%PORT_ARGS% %~1" & shift & goto port_loop )
if /I "%~1"=="-q" ( set "PORT_ARGS=%PORT_ARGS% %~1" & shift & goto port_loop )
echo Unknown port option: %~1 1>&2
exit /b 2

:port_run
if not "%PORT_FROM%"=="" set "PORT_ARGS=%PORT_ARGS% -Pfrom=%PORT_FROM%"
if not "%PORT_TO%"=="" set "PORT_ARGS=%PORT_ARGS% -Pto=%PORT_TO%"
if not "%PORT_FROM_NS%"=="" set "PORT_ARGS=%PORT_ARGS% -PfromNamespace=%PORT_FROM_NS%"
if not "%PORT_TO_NS%"=="" set "PORT_ARGS=%PORT_ARGS% -PtoNamespace=%PORT_TO_NS%"
if not "%PORT_PROJECT%"=="" set "PORT_ARGS=%PORT_ARGS% "-PprojectPath=%PORT_PROJECT%""
if not "%PORT_OUTPUT%"=="" set "PORT_ARGS=%PORT_ARGS% "-Poutput=%PORT_OUTPUT%""
if not "%PORT_DRY_RUN%"=="" set "PORT_ARGS=%PORT_ARGS% -PdryRun=true"
if not "%PORT_APPLY%"=="" set "PORT_ARGS=%PORT_ARGS% -Papply=true"
if not "%PORT_HELP%"=="" set "PORT_ARGS=%PORT_ARGS% -Phelp=true"
java %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain port %PORT_ARGS%
exit /b %ERRORLEVEL%

:parse_module
set "MODULE_FROM="
set "MODULE_TO="
set "MODULE_EXTRA="
shift
:module_loop
if "%~1"=="" goto module_run
if /I "%~1"=="--from" (
  if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
  set "MODULE_FROM=%~2"
  shift
  shift
  goto module_loop
)
if /I "%~1"=="--to" (
  if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
  set "MODULE_TO=%~2"
  shift
  shift
  goto module_loop
)
set "CUR_ARG=%~1"
if "%CUR_ARG:~0,2%"=="-P" (
  echo(%~1| findstr /C:"=" >nul
  if errorlevel 1 (
    if "%~2"=="" ( echo Missing value for %~1 1>&2 & exit /b 2 )
    set "MODULE_EXTRA=%MODULE_EXTRA% "%~1=%~2""
    shift
    shift
  ) else (
    set "MODULE_EXTRA=%MODULE_EXTRA% "%~1""
    shift
  )
  goto module_loop
)
echo Unknown createPortModule option: %~1 1>&2
exit /b 2
:module_run
if not "%MODULE_FROM%"=="" set "MODULE_EXTRA=%MODULE_EXTRA% "-Pfrom=%MODULE_FROM%""
if not "%MODULE_TO%"=="" set "MODULE_EXTRA=%MODULE_EXTRA% "-Pto=%MODULE_TO%""
java %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain createPortModule %MODULE_EXTRA%
exit /b %ERRORLEVEL%

:normal_run
java %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain %*
exit /b %ERRORLEVEL%
