:: SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
:: SPDX-License-Identifier: Apache-2.0

@echo off
setlocal
for /f "tokens=2 delims=:" %%C in ('chcp') do set "NATIVE_OLD_CP=%%C"
chcp 65001 >nul
set "NATIVE_ARCH=%~1"
call :compile_bridge
set "NATIVE_RESULT=%ERRORLEVEL%"
if defined NATIVE_OLD_CP chcp %NATIVE_OLD_CP: =% >nul
exit /b %NATIVE_RESULT%

:compile_bridge
setlocal enabledelayedexpansion

REM 无控制台的 cmd 可能沿用双字节代码页，每行中文注释以 ASCII 标点收尾.
REM 通过 MSVC 编译 remixbridge.dll.
REM 用法为 build_native.bat [x64 或 arm64]，默认选择 x64.
REM 需安装 Visual Studio 的 C++ 工作负载，并设置 JAVA_HOME.
REM
REM 产物写入仓库根目录下的 build/native/win64/ 或 build/native/arm64/.
REM remix-runtime/ 下的运行时目录可能是指向 Packman 共享缓存的目录联接,
REM 切勿把桥接库产物写入这些目录。使用方在准备运行环境或打包时再将桥接库叠加到运行时上.

REM 目标架构.
set "ARCH=%NATIVE_ARCH%"
if "%ARCH%"=="" set "ARCH=x64"

REM 将 ARCH 映射为 vcvarsall 目标。x64 构建使用默认工具集.
REM ARM64 构建在找到 Visual Studio 后，根据 ARM64 C++ 库的位置选择工具集，详见 :pick_arm64_toolset.
set "VCVARS_EXTRA_ARGS="
if /I "%ARCH%"=="x64" (
    set "VCARCH=x64"
) else if /I "%ARCH%"=="arm64" (
    set "VCARCH=x64_arm64"
) else (
    echo ERROR: Unknown architecture: %ARCH%. Use x64 or arm64.
    exit /b 1
)

if /I "%ARCH%"=="x64" if defined LLVM_MINGW_HOME goto :java_headers

REM 通过 vswhere 查找 Visual Studio.
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
if not exist "%VSWHERE%" (
    echo ERROR: vswhere.exe not found. Is Visual Studio installed?
    exit /b 1
)

for /f "usebackq tokens=*" %%i in (`"%VSWHERE%" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "VS_PATH=%%i"
if not defined VS_PATH (
    echo ERROR: No Visual Studio installation found.
    exit /b 1
)

if /I "%ARCH%"=="arm64" (
    call :pick_arm64_toolset
    if errorlevel 1 exit /b 1
)

REM 为目标架构设置 MSVC 环境.
call "%VS_PATH%\VC\Auxiliary\Build\vcvarsall.bat" %VCARCH% %VCVARS_EXTRA_ARGS% >nul 2>&1
if errorlevel 1 (
    echo ERROR: vcvarsall.bat failed. Ensure the MSVC C++ workload is installed.
    if defined VCVARS_EXTRA_ARGS echo        The ARM64 build asked for: %VCVARS_EXTRA_ARGS%
    exit /b 1
)

:java_headers
REM 检查 JAVA_HOME.
if not defined JAVA_HOME (
    echo ERROR: JAVA_HOME is not set.
    exit /b 1
)
if not exist "%JAVA_HOME%\include\jni.h" (
    echo ERROR: jni.h not found in %JAVA_HOME%\include
    exit /b 1
)

REM Remix C 头文件，可通过环境变量 REMIX_INCLUDE 指定目录.
if not defined REMIX_INCLUDE set "REMIX_INCLUDE=%~dp0include"
if not exist "%REMIX_INCLUDE%\remix_c.h" (
    echo ERROR: remix_c.h not found in %REMIX_INCLUDE%
    echo Set REMIX_INCLUDE to the directory containing remix_c.h
    exit /b 1
)

REM 按架构分别输出到仓库内的 build/native/win64/ 或 arm64/ 目录.
if /I "%ARCH%"=="x64" (
    set "OUT_ARCH=win64"
) else (
    set "OUT_ARCH=arm64"
)
set "OUT_DIR=%~dp0..\..\build\native\%OUT_ARCH%"
if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"

echo Compiling remixbridge.dll for %OUT_ARCH% ...
if /I "%ARCH%"=="x64" if defined LLVM_MINGW_HOME goto :llvm_mingw
cl /nologo /O2 /Z7 /LD /EHsc /std:c++17 ^
   /I"%JAVA_HOME%\include" /I"%JAVA_HOME%\include\win32" /I"%REMIX_INCLUDE%" ^
   "%~dp0remixbridge.cpp" "%~dp0water_normals.cpp" ^
   /Fe"%OUT_DIR%\remixbridge.dll" ^
   /Fo"%OUT_DIR%\\" ^
   /link /nologo /DEBUG:FULL /PDB:"%OUT_DIR%\remixbridge.pdb" dbghelp.lib

if errorlevel 1 (
    echo ERROR: Compilation failed.
    exit /b 1
)

echo remixbridge.dll built successfully: %OUT_DIR%\remixbridge.dll
endlocal
exit /b 0

:llvm_mingw
"%LLVM_MINGW_HOME%\bin\clang++.exe" -std=c++17 -fms-extensions -D_WIN32_WINNT=0x0A00 -O2 -gcodeview -shared -static ^
   "-I%JAVA_HOME%\include" "-I%JAVA_HOME%\include\win32" "-I%REMIX_INCLUDE%" ^
   "%~dp0remixbridge.cpp" "%~dp0water_normals.cpp" -ldbghelp -lopengl32 -luser32 ^
   -o "%OUT_DIR%\remixbridge.dll" -Wl,/debug "-Wl,/pdb:%OUT_DIR%\remixbridge.pdb"
exit /b %ERRORLEVEL%

REM ARM64 工具集.
REM /LD 会链接静态 C++ 运行库，因此 ARM64 构建所用的工具集必须含有 lib\arm64\libcpmt.lib.
REM Visual Studio 2026 只为默认工具集安装 ARM64 库。Visual Studio 2022 的默认工具集可能缺少这些库,
REM 例如 14.34，但并排安装的较新版本中可能包含它们.
REM 默认工具集有这些库时就用默认版本，否则选择包含这些库的最新版本.
REM 即便选择默认版本，也要通过 -vcvars_ver 显式指定.
REM 否则只要 Microsoft.VCToolsVersion.v143.default.txt 存在，vcvarsall 就会优先按该文件选择工具集,
REM 而在 Visual Studio 2022 上该文件指定的版本可能比 default.txt 更旧.
:pick_arm64_toolset
set "MSVC_ROOT=%VS_PATH%\VC\Tools\MSVC"
set "DEFAULT_TOOLSET="
set "ARM64_TOOLSET="
set "DEFAULT_TOOLSET_FILE=%VS_PATH%\VC\Auxiliary\Build\Microsoft.VCToolsVersion.default.txt"
if exist "%DEFAULT_TOOLSET_FILE%" (
    for /f "usebackq tokens=1" %%t in ("%DEFAULT_TOOLSET_FILE%") do set "DEFAULT_TOOLSET=%%t"
)
if defined DEFAULT_TOOLSET (
    if exist "%MSVC_ROOT%\!DEFAULT_TOOLSET!\lib\arm64\libcpmt.lib" (
        echo ARM64 toolset: !DEFAULT_TOOLSET! ^(default^)
        set "VCVARS_EXTRA_ARGS=-vcvars_ver=!DEFAULT_TOOLSET!"
        exit /b 0
    )
)
for /f "delims=" %%v in ('dir /b /ad /o-n "%MSVC_ROOT%" 2^>nul') do (
    if not defined ARM64_TOOLSET if exist "%MSVC_ROOT%\%%v\lib\arm64\libcpmt.lib" set "ARM64_TOOLSET=%%v"
)
if not defined ARM64_TOOLSET (
    echo ERROR: No MSVC toolset under %MSVC_ROOT% has the ARM64 C++ libraries.
    echo        Add "MSVC ARM64 build tools" in the Visual Studio Installer.
    exit /b 1
)
echo ARM64 toolset: %ARM64_TOOLSET%
set "VCVARS_EXTRA_ARGS=-vcvars_ver=%ARM64_TOOLSET%"
exit /b 0
