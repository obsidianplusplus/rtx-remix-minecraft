/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * RTX Remix 的 JNI 桥接库 remixbridge.dll。
 *
 * 本文件独立实现 JNI 桥接层。先加载 d3d9.dll 并调用 remixapi_InitializeLibrary 取得 remixapi_Interface 虚函数表，
 * 再将每个 Remix API 方法导出为 JNI 原生函数，供 com.nvidia.rtxremix.RemixBridge 调用。
 */

#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <winternl.h>
#include <unknwn.h>
#include <dbghelp.h>
#include <tlhelp32.h>
#include <malloc.h>
#include <jni.h>
#include <algorithm>
#include <cstring>
#include <cstdint>
#include <cstdio>
#include <ctime>
#include <mutex>
#include <set>
#include <string>
#include <vector>

// 兼容处理。链接 OpenGL 以提供 glSemaphoreParameterui64vEXT，
// 因为 LWJGL 未公开这个函数。
#include <gl/GL.h>
#pragma comment(lib, "opengl32.lib")

#include "remix_c.h"
#include "water_normals.h"

// ════════════════════════════════════════════════════════════════════════════
// 崩溃转储。通过 Windows 异常处理程序写入小型转储和便于阅读的崩溃报告。
//
// 具有 PDB 符号文件时，可使用小型转储深入调试。
// 文本报告可直接阅读，其中包含异常信息、寄存器、
// 出错模块、已加载模块列表以及所有线程的原生调用栈，
// 无需在 Visual Studio 中打开转储即可初步定位崩溃原因。
//
// 两种文件默认写入工作目录（通常是 run/）下的 ./crash/。
// ════════════════════════════════════════════════════════════════════════════

static const char* exceptionCodeName(DWORD code) {
    switch (code) {
        case 0xC0000005: return "EXCEPTION_ACCESS_VIOLATION";
        case 0xC00000FD: return "EXCEPTION_STACK_OVERFLOW";
        case 0xC000008C: return "EXCEPTION_ARRAY_BOUNDS_EXCEEDED";
        case 0xC000001D: return "EXCEPTION_ILLEGAL_INSTRUCTION";
        case 0xC0000094: return "EXCEPTION_INT_DIVIDE_BY_ZERO";
        case 0xC0000096: return "EXCEPTION_PRIV_INSTRUCTION";
        case 0xC0000006: return "EXCEPTION_IN_PAGE_ERROR";
        case 0x80000001: return "EXCEPTION_GUARD_PAGE";
        case 0xC0000374: return "STATUS_HEAP_CORRUPTION";
        case 0xC0000409: return "STATUS_STACK_BUFFER_OVERRUN (__fastfail)";
        default:         return "UNKNOWN";
    }
}

// 将地址解析为“module.dll+0xOFFSET”，未映射时显示“??? (JIT/heap)”。
static void formatAddress(FILE* f, uintptr_t addr) {
    HMODULE mod = nullptr;
    if (GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS |
                           GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                           (LPCSTR)addr, &mod) && mod) {
        char name[MAX_PATH];
        if (GetModuleFileNameA(mod, name, sizeof(name))) {
            const char* base = strrchr(name, '\\');
            base = base ? base + 1 : name;
            fprintf(f, "%s+0x%llX", base, (unsigned long long)(addr - (uintptr_t)mod));
            return;
        }
    }
    fprintf(f, "0x%016llX (JIT/heap)", (unsigned long long)addr);
}

static void writeModuleList(FILE* f) {
    fprintf(f, "\n=== Loaded Modules ===\n");
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPMODULE, GetCurrentProcessId());
    if (snap == INVALID_HANDLE_VALUE) return;
    MODULEENTRY32 me;
    me.dwSize = sizeof(me);
    if (Module32First(snap, &me)) {
        do {
            fprintf(f, "  %016llX - %016llX  %s\n",
                    (unsigned long long)(uintptr_t)me.modBaseAddr,
                    (unsigned long long)((uintptr_t)me.modBaseAddr + me.modBaseSize),
                    me.szModule);
        } while (Module32Next(snap, &me));
    }
    CloseHandle(snap);
}

static void writeRegisters(FILE* f, const CONTEXT* ctx) {
    fprintf(f, "\n=== Registers ===\n");
#if defined(_M_X64)
    fprintf(f, "  RAX=%016llX  RBX=%016llX  RCX=%016llX  RDX=%016llX\n",
            ctx->Rax, ctx->Rbx, ctx->Rcx, ctx->Rdx);
    fprintf(f, "  RSI=%016llX  RDI=%016llX  RSP=%016llX  RBP=%016llX\n",
            ctx->Rsi, ctx->Rdi, ctx->Rsp, ctx->Rbp);
    fprintf(f, "  R8 =%016llX  R9 =%016llX  R10=%016llX  R11=%016llX\n",
            ctx->R8, ctx->R9, ctx->R10, ctx->R11);
    fprintf(f, "  R12=%016llX  R13=%016llX  R14=%016llX  R15=%016llX\n",
            ctx->R12, ctx->R13, ctx->R14, ctx->R15);
    fprintf(f, "  RIP=%016llX  EFLAGS=%08lX\n", ctx->Rip, ctx->EFlags);
#elif defined(_M_ARM64)
    for (int i = 0; i < 28; i += 4)
        fprintf(f, "  X%-2d=%016llX  X%-2d=%016llX  X%-2d=%016llX  X%-2d=%016llX\n",
                i, ctx->X[i], i+1, ctx->X[i+1], i+2, ctx->X[i+2], i+3, ctx->X[i+3]);
    fprintf(f, "  X28=%016llX\n", ctx->X[28]);
    fprintf(f, "  FP =%016llX  LR =%016llX  SP =%016llX  PC =%016llX\n",
            ctx->Fp, ctx->Lr, ctx->Sp, ctx->Pc);
    fprintf(f, "  CPSR=%08lX\n", ctx->Cpsr);
#endif
}

static void walkStack(FILE* f, HANDLE process, HANDLE thread, CONTEXT ctx) {
    STACKFRAME64 frame = {};
#if defined(_M_X64)
    DWORD machineType     = IMAGE_FILE_MACHINE_AMD64;
    frame.AddrPC.Offset    = ctx.Rip;
    frame.AddrFrame.Offset = ctx.Rbp;
    frame.AddrStack.Offset = ctx.Rsp;
#elif defined(_M_ARM64)
    DWORD machineType     = IMAGE_FILE_MACHINE_ARM64;
    frame.AddrPC.Offset    = ctx.Pc;
    frame.AddrFrame.Offset = ctx.Fp;
    frame.AddrStack.Offset = ctx.Sp;
#endif
    frame.AddrPC.Mode      = AddrModeFlat;
    frame.AddrFrame.Mode   = AddrModeFlat;
    frame.AddrStack.Mode   = AddrModeFlat;

    for (int i = 0; i < 64; i++) {
        if (!StackWalk64(machineType, process, thread,
                         &frame, &ctx, nullptr,
                         SymFunctionTableAccess64, SymGetModuleBase64, nullptr))
            break;
        if (frame.AddrPC.Offset == 0) break;

        fprintf(f, "    [%2d] ", i);
        formatAddress(f, (uintptr_t)frame.AddrPC.Offset);
        fprintf(f, "\n");
    }
}

static void writeAllThreadStacks(FILE* f, DWORD faultingTid, EXCEPTION_POINTERS* ep) {
    HANDLE process = GetCurrentProcess();
    SymInitialize(process, nullptr, TRUE);

    // 先处理出错线程，直接使用异常上下文。
    fprintf(f, "\n=== Faulting Thread (TID %lu) ===\n", faultingTid);
    walkStack(f, process, GetCurrentThread(), *ep->ContextRecord);

    fprintf(f, "\n=== Other Threads ===\n");
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
    if (snap != INVALID_HANDLE_VALUE) {
        THREADENTRY32 te;
        te.dwSize = sizeof(te);
        DWORD pid = GetCurrentProcessId();
        if (Thread32First(snap, &te)) {
            do {
                if (te.th32OwnerProcessID != pid) continue;
                if (te.th32ThreadID == faultingTid) continue;

                HANDLE th = OpenThread(THREAD_GET_CONTEXT | THREAD_SUSPEND_RESUME |
                                       THREAD_QUERY_INFORMATION, FALSE, te.th32ThreadID);
                if (!th) continue;

                SuspendThread(th);
                CONTEXT ctx = {};
                ctx.ContextFlags = CONTEXT_FULL;
                if (GetThreadContext(th, &ctx)) {
                    fprintf(f, "\n  Thread %lu:\n", te.th32ThreadID);
                    walkStack(f, process, th, ctx);
                }
                ResumeThread(th);
                CloseHandle(th);
            } while (Thread32Next(snap, &te));
        }
        CloseHandle(snap);
    }

    SymCleanup(process);
}

// 由 Java 通过 RemixBridge.setCrashDumpDetail 设置，参见 writeCrashFiles。
static volatile bool g_crashDumpDetail = false;

// writeCrashFiles 的文件输出目录。Java 在运行时加载前
// 通过 RemixBridge.setCrashDirectory 指定，
// 避免处理程序依赖启动器选定的工作目录拼接路径。
// 下文使用的最长文件名在文件夹路径之后需要 33 个字符。
static const size_t kCrashFileNameRoom = 34;
static wchar_t g_crashDir[MAX_PATH - kCrashFileNameRoom] = L"crash";

// 针对指定异常同时写入 .dmp 转储和 .txt 崩溃报告。
static void writeCrashFiles(EXCEPTION_POINTERS* ep) {
    static volatile LONG dumping = 0;
    if (InterlockedCompareExchange(&dumping, 1, 0) != 0)
        return;

    CreateDirectoryW(g_crashDir, nullptr);

    char tag[32];
    time_t now = time(nullptr);
    struct tm tm;
    localtime_s(&tm, &now);
    snprintf(tag, sizeof(tag), "%04d%02d%02d_%02d%02d%02d",
             tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday,
             tm.tm_hour, tm.tm_min, tm.tm_sec);

    // ── 小型转储 ──
    char dmpName[64];
    snprintf(dmpName, sizeof(dmpName), "minidump_%s.dmp", tag);
    wchar_t dmpPath[MAX_PATH];
    swprintf_s(dmpPath, L"%ls\\%hs", g_crashDir, dmpName);

    HANDLE dmpFile = CreateFileW(dmpPath, GENERIC_WRITE, 0, nullptr,
                                 CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (dmpFile != INVALID_HANDLE_VALUE) {
        MINIDUMP_EXCEPTION_INFORMATION mei;
        mei.ThreadId          = GetCurrentThreadId();
        mei.ExceptionPointers = ep;
        mei.ClientPointers    = FALSE;

        // 仅在显式要求时启用 MiniDumpWithIndirectlyReferencedMemory。
        // 此选项会复制栈中指针指向的内存。游戏主线程
        // 在整个会话期间都持有指向启动参数的指针，
        // 其中包含启动器传入的访问令牌。
        // 玩家可能把转储作为附件提交到公开的问题报告中。
        DWORD flags = MiniDumpWithDataSegs
                    | MiniDumpWithHandleData
                    | MiniDumpWithThreadInfo
                    | MiniDumpWithUnloadedModules
                    | MiniDumpWithFullMemoryInfo;
        if (g_crashDumpDetail)
            flags |= MiniDumpWithIndirectlyReferencedMemory;

        MiniDumpWriteDump(GetCurrentProcess(), GetCurrentProcessId(),
                          dmpFile, (MINIDUMP_TYPE)flags, &mei, nullptr, nullptr);
        CloseHandle(dmpFile);
    }

    // ── 文本崩溃报告 ──
    wchar_t txtPath[MAX_PATH];
    swprintf_s(txtPath, L"%ls\\crash_report_%hs.txt", g_crashDir, tag);

    DWORD code = ep->ExceptionRecord->ExceptionCode;

    FILE* f = _wfopen(txtPath, L"w");
    if (f) {
        fprintf(f, "=== RTX Remix for Minecraft: Crash Report ===\n");
        // 只写文件名。转储与本报告位于同一目录，
        // 且文件夹路径可能包含 C 区域设置无法显示的字符。
        fprintf(f, "Minidump: %s\n\n", dmpName);

        fprintf(f, "Exception: 0x%08lX (%s)\n",
                code, exceptionCodeName(code));
        fprintf(f, "Address:   ");
        formatAddress(f, (uintptr_t)ep->ExceptionRecord->ExceptionAddress);
        fprintf(f, "\n");

        if (code == EXCEPTION_ACCESS_VIOLATION && ep->ExceptionRecord->NumberParameters >= 2) {
            const char* op = ep->ExceptionRecord->ExceptionInformation[0] == 0 ? "reading"
                           : ep->ExceptionRecord->ExceptionInformation[0] == 1 ? "writing"
                           : "executing";
            fprintf(f, "Fault:     %s 0x%016llX\n",
                    op, (unsigned long long)ep->ExceptionRecord->ExceptionInformation[1]);
        }

        fprintf(f, "Thread:    %lu\n", GetCurrentThreadId());
        fprintf(f, "Process:   %lu\n", GetCurrentProcessId());

        writeRegisters(f, ep->ContextRecord);
        writeAllThreadStacks(f, GetCurrentThreadId(), ep);
        writeModuleList(f);

        fclose(f);
    }
}

// 只有所有处理程序都无法处理异常时，才会触发未处理异常筛选器。
// 这些处理程序包括 JVM 用于安全点轮询、隐式空引用检查和
// 栈溢出检测的向量化异常处理程序（VEH）。此时才判定为真正的崩溃。
static LPTOP_LEVEL_EXCEPTION_FILTER g_prevFilter = nullptr;

static LONG WINAPI crashExceptionFilter(EXCEPTION_POINTERS* ep) {
    writeCrashFiles(ep);

    if (g_prevFilter)
        return g_prevFilter(ep);
    return EXCEPTION_CONTINUE_SEARCH;
}

static void installCrashHandler() {
    g_prevFilter = SetUnhandledExceptionFilter(crashExceptionFilter);
}

// 执行 installCrashHandler 后，运行时在 CreateD3D9 中启动 Crashpad，
// 其筛选器随即替换当前筛选器。只有本筛选器仍处于安装状态时才恢复先前的筛选器，
// 从而确保 Crashpad 在受保护的 Shutdown 调用期间及结束后
// 仍能捕获故障。
static void uninstallCrashHandler() {
    LPTOP_LEVEL_EXCEPTION_FILTER current = SetUnhandledExceptionFilter(g_prevFilter);
    if (current != crashExceptionFilter)
        SetUnhandledExceptionFilter(current);
    g_prevFilter = nullptr;
}

// ════════════════════════════════════════════════════════════════════════════
// Remix 调用保护。将 Remix 调用内部的故障作为未处理异常上报。
//
// Remix 调用在 Java 线程中执行。在 x64 上，HotSpot 自身的结构化异常处理（SEH）栈帧
// 位于运行时故障位置与未处理异常筛选器之间。
// HotSpot 会先看到故障，写入 hs_err_pid*.log 并以代码 1 退出，
// 这样 Crashpad 的筛选器和 crashExceptionFilter 都不会执行。
// remixCall 在运行时与 HotSpot 之间插入一帧 __try。
// 只有运行时内部所有异常处理程序都拒绝处理异常时，其筛选器才执行，
// 将致命故障传递给进程顶层筛选器，
// 等同于异常从未被处理。只要 Crashpad 正在运行，该筛选器就不会返回。
// Crashpad 的处理进程写入转储后，以异常码终止游戏。
// 如果筛选器返回，则仍由 HotSpot 按原流程报告故障。
//
// 此转发逻辑只在 x64 上验证过，因此只对该架构启用。
// 其他架构的保护逻辑仍将全部故障留给 HotSpot。
// 在 x64 上也可通过 RemixBridge.setRemixFaultForwarding(false) 关闭转发，
// 让 HotSpot 生成包含 Java 栈帧的 hs_err_pid*.log。
// ════════════════════════════════════════════════════════════════════════════

static volatile LONG g_forwardRemixFaults = 1;
static uintptr_t g_jvmImageBegin = 0;
static uintptr_t g_jvmImageEnd   = 0;

// 记录 jvm.dll 的映射范围，使筛选器无需查询加载器就能判断故障是否出自 HotSpot。
// 这是因为发生故障的线程可能正持有加载器锁。
static void recordJvmImage() {
    HMODULE jvm = GetModuleHandleW(L"jvm.dll");
    if (!jvm) return;
    auto dos = (const IMAGE_DOS_HEADER*)jvm;
    auto nt  = (const IMAGE_NT_HEADERS*)((const uint8_t*)jvm + dos->e_lfanew);
    g_jvmImageBegin = (uintptr_t)jvm;
    g_jvmImageEnd   = g_jvmImageBegin + nt->OptionalHeader.SizeOfImage;
}

// 下列故障只能由 HotSpot 报告，无法恢复。C++ 异常也属于这一类，
// 因为异常进入保护层时已经逸出运行时，如果内部有 catch 能够处理，
// 早已结束查找。另有几类故障始终交给 HotSpot 处理，包括栈溢出和保护页异常。
// HotSpot 管理 Java 线程的栈保护区，允许原生代码继续进入黄色区域，
// 而筛选器在耗尽的栈上执行时自身也可能发生故障。
// 浮点异常可由 HotSpot 重置 MXCSR 后恢复，
// 断点也交由 HotSpot 处理。
static bool isFatalRemixFault(DWORD code) {
    switch (code) {
        case EXCEPTION_ACCESS_VIOLATION:
        case EXCEPTION_IN_PAGE_ERROR:
        case EXCEPTION_ILLEGAL_INSTRUCTION:
        case EXCEPTION_PRIV_INSTRUCTION:
        case EXCEPTION_INT_DIVIDE_BY_ZERO:
        case EXCEPTION_INT_OVERFLOW:
        case EXCEPTION_ARRAY_BOUNDS_EXCEEDED:
        case EXCEPTION_DATATYPE_MISALIGNMENT:
        case EXCEPTION_NONCONTINUABLE_EXCEPTION:
        case 0xE06D7363: // MSVC 的 C++ 异常。
            return true;
        default:
            return false;
    }
}

static LONG remixFaultFilter(EXCEPTION_POINTERS* ep) {
#if !defined(_M_X64)
    (void)ep;
    return EXCEPTION_CONTINUE_SEARCH;
#else
    if (!g_forwardRemixFaults)
        return EXCEPTION_CONTINUE_SEARCH;
    const EXCEPTION_RECORD* record = ep->ExceptionRecord;
    if (!isFatalRemixFault(record->ExceptionCode))
        return EXCEPTION_CONTINUE_SEARCH;

    const uintptr_t pc = (uintptr_t)record->ExceptionAddress;
    if (pc >= g_jvmImageBegin && pc < g_jvmImageEnd)
        return EXCEPTION_CONTINUE_SEARCH;

    // 若访问位置落在当前线程自身预留的栈范围内，说明栈空间已经耗尽，
    // 转发后的筛选器也没有足够的栈空间运行。
    if (record->ExceptionCode == EXCEPTION_ACCESS_VIOLATION && record->NumberParameters >= 2) {
        ULONG_PTR stackLow = 0, stackHigh = 0;
        GetCurrentThreadStackLimits(&stackLow, &stackHigh);
        const ULONG_PTR target = record->ExceptionInformation[1];
        if (target >= stackLow && target < stackHigh)
            return EXCEPTION_CONTINUE_SEARCH;
    }

    // 附加调试器时，未处理异常会交给调试器，不会进入顶层筛选器。
    if (IsDebuggerPresent())
        return EXCEPTION_CONTINUE_SEARCH;

    // 只转发一次。若转发后的筛选器自身出错，或另一线程同时出错，
    // 则交给 HotSpot 处理。
    static volatile LONG forwarded = 0;
    if (InterlockedCompareExchange(&forwarded, 1, 0) != 0)
        return EXCEPTION_CONTINUE_SEARCH;

    // Windows 没有用于读取顶层筛选器的函数，
    // 只能通过设置函数返回它替换掉的筛选器。
    LPTOP_LEVEL_EXCEPTION_FILTER topLevel = SetUnhandledExceptionFilter(nullptr);
    SetUnhandledExceptionFilter(topLevel);
    if (topLevel)
        topLevel(ep);

    // 无论转发后的筛选器返回什么，线程仍归 HotSpot 所有，
    // 进程也应当由 HotSpot 结束。
    return EXCEPTION_CONTINUE_SEARCH;
#endif
}

// 在保护范围内执行一次运行时调用。函数体只包含调用本身，
// 以免将桥接层自身参数转换时的故障误报为运行时故障。
// 筛选器不会返回 EXCEPTION_EXECUTE_HANDLER，
// 因此永远不会执行 __except 代码块。
template <typename Call>
static auto remixCall(Call&& call) -> decltype(call()) {
    __try {
        return call();
    } __except (remixFaultFilter(GetExceptionInformation())) {
    }
    return decltype(call())();
}

// Tracy 性能分析。在运行时动态解析 ___tracy_* 符号，
// 让 Java 计时区域与 dxvk-remix 的计时区域显示在同一时间线上。
// 此处无法使用 TRACY_IMPORTS，因为链接的是不含 Tracy 符号的
// Windows SDK d3d9.lib。启用 Tracy 的运行时只有一个客户端，
// 由 d3d9.dll 或它导入的 usdg.dll 导出。
struct TracyCZoneCtx { uint32_t id; int active; };

using FnAllocSrclocName = uint64_t(*)(uint32_t line, const char* source, size_t sourceSz,
                                       const char* function, size_t functionSz,
                                       const char* name, size_t nameSz);
using FnEmitZoneBeginAlloc = TracyCZoneCtx(*)(uint64_t srcloc, int active);
using FnEmitZoneEnd = void(*)(TracyCZoneCtx ctx);
using FnSetThreadName = void(*)(const char* name);
using FnEmitPlot = void(*)(const char* name, double value);
using FnEmitMessage = void(*)(const char* text, size_t size, int callstack);
using FnEmitFrameMark = void(*)(const char* name);

static FnAllocSrclocName    s_allocSrclocName;
static FnEmitZoneBeginAlloc s_emitZoneBeginAlloc;
static FnEmitZoneEnd        s_emitZoneEnd;
static FnSetThreadName      s_setThreadName;
static FnEmitPlot           s_emitPlot;
static FnEmitMessage        s_emitMessage;
static FnEmitFrameMark      s_emitFrameMark;
static std::mutex           s_tracyMutex;
static bool                 s_tracyResolved = false;
static bool                 s_tracyAvailable = false;
static bool                 s_tracyEnabled = false;

// 按查找顺序列出可能导出 Tracy 客户端的运行时模块。
static const char* const TRACY_CLIENT_MODULES[] = { "d3d9.dll", "usdg.dll" };

static void resetTracyFunctionsLocked() {
    s_allocSrclocName = nullptr;
    s_emitZoneBeginAlloc = nullptr;
    s_emitZoneEnd = nullptr;
    s_setThreadName = nullptr;
    s_emitPlot = nullptr;
    s_emitMessage = nullptr;
    s_emitFrameMark = nullptr;
    s_tracyResolved = false;
    s_tracyAvailable = false;
}

static bool initTracyFunctionsLocked() {
    if (!s_tracyEnabled) return false;
    if (s_tracyResolved) return s_tracyAvailable;

    if (!GetModuleHandleA("d3d9.dll")) return false;

    // usdg.dll 是 d3d9.dll 的静态导入项，因此会随 d3d9.dll 一起加载。
    HMODULE client = nullptr;
    for (const char* name : TRACY_CLIENT_MODULES) {
        HMODULE module = GetModuleHandleA(name);
        if (module && GetProcAddress(module, "___tracy_emit_zone_begin_alloc")) {
            client = module;
            break;
        }
    }

    if (client) {
        s_allocSrclocName    = (FnAllocSrclocName)   GetProcAddress(client, "___tracy_alloc_srcloc_name");
        s_emitZoneBeginAlloc = (FnEmitZoneBeginAlloc)GetProcAddress(client, "___tracy_emit_zone_begin_alloc");
        s_emitZoneEnd        = (FnEmitZoneEnd)       GetProcAddress(client, "___tracy_emit_zone_end");
        s_setThreadName      = (FnSetThreadName)     GetProcAddress(client, "___tracy_set_thread_name");
        s_emitPlot           = (FnEmitPlot)          GetProcAddress(client, "___tracy_emit_plot");
        s_emitMessage        = (FnEmitMessage)       GetProcAddress(client, "___tracy_emit_message");
        s_emitFrameMark      = (FnEmitFrameMark)     GetProcAddress(client, "___tracy_emit_frame_mark");
    }

    s_tracyAvailable = s_allocSrclocName && s_emitZoneBeginAlloc && s_emitZoneEnd;
    s_tracyResolved = true;
    return s_tracyAvailable;
}

// ════════════════════════════════════════════════════════════════════════════
// 全局状态由 initialize() 填充，供其余函数读取。
// ════════════════════════════════════════════════════════════════════════════

static HMODULE          g_remixDll   = nullptr;
static remixapi_Interface g_remix    = {};
static bool             g_inited     = false;

// ════════════════════════════════════════════════════════════════════════════
// 辅助函数
// ════════════════════════════════════════════════════════════════════════════

static void fillSurface(JNIEnv* env, remixapi_MeshInfoSurfaceTriangles& surf,
                         jobject vertBuf, jint vertCount,
                         jobject idxBuf, jint idxCount,
                         jlong material,
                         jint flags,
                         jint bonesPerVertex,
                         jobject blendWeightBuf, jint blendWeightCount,
                         jobject blendIndexBuf, jint blendIndexCount)
{
    memset(&surf, 0, sizeof(surf));

    if (vertBuf) {
        surf.vertices_values = (const remixapi_HardcodedVertex*)
            env->GetDirectBufferAddress(vertBuf);
    }
    surf.vertices_count = (uint64_t)vertCount;

    if (idxBuf) {
        surf.indices_values = (const uint32_t*)
            env->GetDirectBufferAddress(idxBuf);
    }
    surf.indices_count = (uint64_t)idxCount;

    surf.material = (remixapi_MaterialHandle)(uintptr_t)material;
    surf.flags = (remixapi_MeshInfoSurfaceTrianglesFlags)flags;

    if (bonesPerVertex > 0 && blendWeightBuf && blendIndexBuf) {
        surf.skinning_hasvalue = 1;
        surf.skinning_value.bonesPerVertex = (uint32_t)bonesPerVertex;
        surf.skinning_value.blendWeights_values = (const float*)
            env->GetDirectBufferAddress(blendWeightBuf);
        surf.skinning_value.blendWeights_count = (uint32_t)blendWeightCount;
        surf.skinning_value.blendIndices_values = (const uint32_t*)
            env->GetDirectBufferAddress(blendIndexBuf);
        surf.skinning_value.blendIndices_count = (uint32_t)blendIndexCount;
    }
}

// 将多个并行的 Java 数组转换为表面数组。返回的指针由调用方所有，
// 内存可能来自栈或堆。数量较少时使用 alloca，
// 否则在堆上分配。
#define MAX_STACK_SURFACES 16

static remixapi_MeshInfoSurfaceTriangles* buildSurfaces(
    JNIEnv* env, jint surfaceCount,
    jobjectArray vertexBuffers, jintArray vertexCounts,
    jobjectArray indexBuffers, jintArray indexCounts,
    jlongArray materialHandles,
    jintArray jFlags,
    jintArray jBonesPerVertex,
    jobjectArray blendWeightBuffers, jintArray blendWeightCounts,
    jobjectArray blendIndexBuffers, jintArray blendIndexCounts,
    remixapi_MeshInfoSurfaceTriangles* stackBuf)
{
    remixapi_MeshInfoSurfaceTriangles* surfs =
        (surfaceCount <= MAX_STACK_SURFACES) ? stackBuf
        : new remixapi_MeshInfoSurfaceTriangles[surfaceCount];

    jint*  vc  = env->GetIntArrayElements(vertexCounts, nullptr);
    jint*  ic  = env->GetIntArrayElements(indexCounts, nullptr);
    jlong* mh  = env->GetLongArrayElements(materialHandles, nullptr);
    jint*  flags = env->GetIntArrayElements(jFlags, nullptr);
    jint*  bpv = jBonesPerVertex ? env->GetIntArrayElements(jBonesPerVertex, nullptr) : nullptr;
    jint*  bwc = blendWeightCounts ? env->GetIntArrayElements(blendWeightCounts, nullptr) : nullptr;
    jint*  bic = blendIndexCounts ? env->GetIntArrayElements(blendIndexCounts, nullptr) : nullptr;

    for (jint i = 0; i < surfaceCount; i++) {
        jobject vb  = env->GetObjectArrayElement(vertexBuffers, i);
        jobject ib  = env->GetObjectArrayElement(indexBuffers, i);
        jobject bwb = blendWeightBuffers ? env->GetObjectArrayElement(blendWeightBuffers, i) : nullptr;
        jobject bib = blendIndexBuffers  ? env->GetObjectArrayElement(blendIndexBuffers, i)  : nullptr;

        fillSurface(env, surfs[i], vb, vc[i], ib, ic[i], mh[i], flags[i],
                     bpv ? bpv[i] : 0, bwb, bwc ? bwc[i] : 0, bib, bic ? bic[i] : 0);

        env->DeleteLocalRef(vb);
        env->DeleteLocalRef(ib);
        if (bwb) env->DeleteLocalRef(bwb);
        if (bib) env->DeleteLocalRef(bib);
    }

    env->ReleaseIntArrayElements(vertexCounts, vc, JNI_ABORT);
    env->ReleaseIntArrayElements(indexCounts, ic, JNI_ABORT);
    env->ReleaseLongArrayElements(materialHandles, mh, JNI_ABORT);
    env->ReleaseIntArrayElements(jFlags, flags, JNI_ABORT);
    if (bpv) env->ReleaseIntArrayElements(jBonesPerVertex, bpv, JNI_ABORT);
    if (bwc) env->ReleaseIntArrayElements(blendWeightCounts, bwc, JNI_ABORT);
    if (bic) env->ReleaseIntArrayElements(blendIndexCounts, bic, JNI_ABORT);

    return surfs;
}

static void freeSurfaces(remixapi_MeshInfoSurfaceTriangles* surfs,
                          remixapi_MeshInfoSurfaceTriangles* stackBuf) {
    if (surfs != stackBuf) delete[] surfs;
}


namespace {
template <typename T>
bool setJavaInstanceField(JNIEnv *env, jclass java_class,
                          jobject java_dstInstance, const char *java_fieldName,
                          T *c_srcValue) = delete;
template <>
bool setJavaInstanceField(JNIEnv *env, jclass java_class,
                          jobject java_dstInstance, const char *java_fieldName,
                          uint64_t *c_srcValue) {
  jfieldID fid = env->GetFieldID(java_class, java_fieldName, "J");
  if (fid == nullptr) {
    return false;
  }
  static_assert(sizeof(jlong) == sizeof(*c_srcValue), "Size mismatch");
  env->SetLongField(java_dstInstance, fid, *c_srcValue);
  return true;
}
template <>
bool setJavaInstanceField(JNIEnv *env, jclass java_class,
                          jobject java_dstInstance, const char *java_fieldName,
                          int32_t *c_srcValue) {
  jfieldID fid = env->GetFieldID(java_class, java_fieldName, "I");
  if (fid == nullptr) {
    return false;
  }
  static_assert(sizeof(jint) == sizeof(*c_srcValue), "Size mismatch");
  env->SetIntField(java_dstInstance, fid, (jint)*c_srcValue);
  return true;
}
template <>
bool setJavaInstanceField(JNIEnv *env, jclass java_class,
                          jobject java_dstInstance, const char *java_fieldName,
                          remixapi_ImageFormat *c_srcValue) {
  static_assert(sizeof(*c_srcValue) == sizeof(int32_t), "Size mismatch");
  return setJavaInstanceField<int32_t>(env, java_class, java_dstInstance,
                                       java_fieldName, (int32_t *)c_srcValue);
}
} // 匿名命名空间结束。

static std::wstring wideString(JNIEnv* env, jstring jText)
{
    const jsize length = env->GetStringLength(jText);
    std::wstring text((size_t)length, L'\0');
    env->GetStringRegion(jText, 0, length, (jchar*)text.data());
    return text;
}

static jint initializeRuntime(const wchar_t* dllPath)
{
    // 提取父目录供 SetDllDirectoryW 使用。
    wchar_t parentDir[MAX_PATH];
    wcscpy_s(parentDir, dllPath);
    wchar_t* lastSlash = wcsrchr(parentDir, L'\\');
    if (!lastSlash) lastSlash = wcsrchr(parentDir, L'/');
    if (lastSlash) *lastSlash = L'\0';
    else parentDir[0] = L'\0';

    if (parentDir[0] != L'\0') {
        SetDllDirectoryW(parentDir);
    }

    g_remixDll = LoadLibraryW(dllPath);
    if (!g_remixDll) {
        return REMIXAPI_ERROR_CODE_LOAD_LIBRARY_FAILURE;
    }

    auto pfnInit = (PFN_remixapi_InitializeLibrary)
        GetProcAddress(g_remixDll, "remixapi_InitializeLibrary");
    if (!pfnInit) {
        FreeLibrary(g_remixDll);
        g_remixDll = nullptr;
        return REMIXAPI_ERROR_CODE_GET_PROC_ADDRESS_FAILURE;
    }

    remixapi_InitializeLibraryInfo initInfo = {};
    initInfo.sType   = REMIXAPI_STRUCT_TYPE_INITIALIZE_LIBRARY_INFO;
    initInfo.version = REMIXAPI_VERSION_MAKE(
        REMIXAPI_VERSION_MAJOR, REMIXAPI_VERSION_MINOR, REMIXAPI_VERSION_PATCH);

    memset(&g_remix, 0, sizeof(g_remix));

    recordJvmImage();
    remixapi_ErrorCode rc = remixCall([&] { return pfnInit(&initInfo, &g_remix); });
    if (rc == REMIXAPI_ERROR_CODE_SUCCESS) {
        // 检查 ABI 是否完整。运行时所依赖的所有函数指针都必须已填充。
        // 若虚函数表只有部分条目，说明加载的 d3d9.dll
        // 来自较早的次版本，当时尚未在结构末尾增加这些成员。
        // 运行时的 isVersionCompatible 本应先发现此问题，
        // 这里仍做额外检查，以兼容自定义运行时或其分支。
        if (!g_remix.UpdateTextureFromMemory || !g_remix.UpdateMaterial
                || !g_remix.GetConfigVariableResolved) {
            fprintf(stderr,
                "[remixbridge] FATAL: loaded Remix runtime is missing "
                "required vtable tail entries. "
                "This indicates an ABI mismatch: expected REMIXAPI v%d.%d.%d "
                "or newer.\n",
                REMIXAPI_VERSION_MAJOR, REMIXAPI_VERSION_MINOR, REMIXAPI_VERSION_PATCH);
            fflush(stderr);
            memset(&g_remix, 0, sizeof(g_remix));
            FreeLibrary(g_remixDll);
            g_remixDll = nullptr;
            return REMIXAPI_ERROR_CODE_INCOMPATIBLE_VERSION;
        }
        g_inited = true;
        {
            std::lock_guard<std::mutex> lock(s_tracyMutex);
            s_tracyEnabled = true;
            resetTracyFunctionsLocked();
        }
        installCrashHandler();
    }
    return (jint)rc;
}

// ════════════════════════════════════════════════════════════════════════════
// JNI 导出函数 com_nvidia_rtxremix_RemixBridge_*。
// ════════════════════════════════════════════════════════════════════════════

extern "C" {

// ─── 独立生成纹理 ─────────────────────────────────────────────────────

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_waterNormalsTextureSize(
    JNIEnv*, jclass)
{
    return static_cast<jlong>(water_normals::textureSize());
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_generateWaterNormals(
    JNIEnv* env, jclass, jobject jOutput, jlong seed, jdoubleArray jTimings, jbyteArray jError)
{
    if (!jOutput)
        return 1;

    void* output = env->GetDirectBufferAddress(jOutput);
    const jlong outputSize = env->GetDirectBufferCapacity(jOutput);
    if (!output || outputSize < 0)
        return 1;

    std::string error;
    water_normals::Stats stats{};
    const jint status = water_normals::generate(
        static_cast<std::uint8_t*>(output),
        static_cast<std::size_t>(outputSize),
        static_cast<std::uint64_t>(seed),
        &stats,
        &error);
    if (jTimings) {
        const jsize capacity = env->GetArrayLength(jTimings);
        const jdouble timings[] = {
            stats.generationSeconds,
        };
        env->SetDoubleArrayRegion(
            jTimings, 0, std::min<jsize>(capacity, 1), timings);
    }
    if (jError && !error.empty()) {
        const jsize capacity = env->GetArrayLength(jError);
        const jsize count = std::min<jsize>(
            capacity > 0 ? capacity - 1 : 0,
            static_cast<jsize>(error.size()));
        if (count > 0)
            env->SetByteArrayRegion(jError, 0, count, reinterpret_cast<const jbyte*>(error.data()));
        if (capacity > 0) {
            const jbyte terminator = 0;
            env->SetByteArrayRegion(jError, count, 1, &terminator);
        }
    }
    return status;
}

// ─── 初始化 ───────────────────────────────────────────────────────────

// 开发工具在短时子进程中使用的纯 C 入口。
// 此处刻意与 Java 使用相同的初始化流程，
// 使 Remix API 的兼容性始终由桥接层统一判断，启动器无需自行决定。
__declspec(dllexport) jint remixbridge_probe_runtime(const wchar_t* dllPath)
{
    if (!dllPath || !dllPath[0]) {
        return REMIXAPI_ERROR_CODE_LOAD_LIBRARY_FAILURE;
    }
    return initializeRuntime(dllPath);
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_initialize(JNIEnv* env, jclass, jstring jDllPath)
{
    const char* path = env->GetStringUTFChars(jDllPath, nullptr);

    // 将 UTF-8 路径转换为宽字符串，供 SetDllDirectoryW 和 LoadLibraryW 使用。
    int wlen = MultiByteToWideChar(CP_UTF8, 0, path, -1, nullptr, 0);
    wchar_t* wpath = (wchar_t*)_alloca(wlen * sizeof(wchar_t));
    MultiByteToWideChar(CP_UTF8, 0, path, -1, wpath, wlen);

    env->ReleaseStringUTFChars(jDllPath, path);

    return initializeRuntime(wpath);
}

// ─── 进程命令行 ─────────────────────────────────────────────────────

// 崩溃转储会从进程环境块（PEB）复制进程参数，
// 所以敏感信息清除必须作用于这份副本。
static UNICODE_STRING& pebCommandLine() {
    return NtCurrentTeb()->ProcessEnvironmentBlock->ProcessParameters->CommandLine;
}

JNIEXPORT jstring JNICALL
Java_com_nvidia_rtxremix_RemixBridge_processCommandLine(JNIEnv* env, jclass)
{
    const UNICODE_STRING& commandLine = pebCommandLine();
    return env->NewString((const jchar*)commandLine.Buffer,
        (jsize)(commandLine.Length / sizeof(WCHAR)));
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_overwriteProcessCommandLine(JNIEnv* env, jclass,
    jstring jReplacement)
{
    UNICODE_STRING& commandLine = pebCommandLine();
    const jsize length = (jsize)(commandLine.Length / sizeof(WCHAR));
    if (!jReplacement || env->GetStringLength(jReplacement) != length)
        return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;

    std::vector<WCHAR> replacement(length);
    env->GetStringRegion(jReplacement, 0, length, (jchar*)replacement.data());

    // GetCommandLineA 返回进程启动时生成的 ANSI 副本，容量按原始命令行确定。
    // 转换后的替换文本必须能放入其中。
    // 若被清除的字符原先占多个字节，替换文本就会变短。
    char* ansi = GetCommandLineA();
    const size_t originalAnsiLength = strlen(ansi);
    const int ansiLength = WideCharToMultiByte(CP_ACP, 0, replacement.data(), length,
        nullptr, 0, nullptr, nullptr);
    if (ansiLength <= 0 || (size_t)ansiLength > originalAnsiLength)
        return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;

    // GetCommandLineW 通常直接返回 PEB 缓冲区。
    // 如果同一命令行还存在单独的宽字符副本，也要同步更新。
    WCHAR* wide = GetCommandLineW();
    const bool separateWideCopy = wide != commandLine.Buffer
        && wcslen(wide) == (size_t)length
        && wmemcmp(wide, commandLine.Buffer, length) == 0;

    wmemcpy(commandLine.Buffer, replacement.data(), length);
    if (separateWideCopy)
        wmemcpy(wide, replacement.data(), length);
    WideCharToMultiByte(CP_ACP, 0, replacement.data(), length, ansi, ansiLength, nullptr, nullptr);
    // 清零至原始终止符并包含终止符本身，
    // 避免替换前的敏感值在新行尾之后残留任何字节。
    SecureZeroMemory(ansi + ansiLength, originalAnsiLength - ansiLength + 1);
    return REMIXAPI_ERROR_CODE_SUCCESS;
}

// ─── 进程环境 ───────────────────────────────────────────────────────

JNIEXPORT jstring JNICALL
Java_com_nvidia_rtxremix_RemixBridge_processWorkingDirectory(JNIEnv* env, jclass)
{
    // 未提供缓冲区时，返回的长度包含终止符。
    // 提供缓冲区时，返回的长度不含终止符。
    const DWORD size = GetCurrentDirectoryW(0, nullptr);
    if (size == 0)
        return nullptr;
    std::vector<WCHAR> directory(size);
    const DWORD length = GetCurrentDirectoryW(size, directory.data());
    if (length == 0 || length >= size)
        return nullptr;
    return env->NewString((const jchar*)directory.data(), (jsize)length);
}

JNIEXPORT jboolean JNICALL
Java_com_nvidia_rtxremix_RemixBridge_setProcessEnvironmentVariable(JNIEnv* env, jclass,
    jstring jName, jstring jValue)
{
    if (!jName || !jValue)
        return JNI_FALSE;
    const std::wstring name = wideString(env, jName);
    const std::wstring value = wideString(env, jValue);
    return SetEnvironmentVariableW(name.c_str(), value.c_str()) ? JNI_TRUE : JNI_FALSE;
}

// ─── 崩溃转储 ───────────────────────────────────────────────────────

JNIEXPORT void JNICALL
Java_com_nvidia_rtxremix_RemixBridge_setCrashDumpDetail(JNIEnv*, jclass, jboolean full)
{
    g_crashDumpDetail = full;
}

JNIEXPORT jboolean JNICALL
Java_com_nvidia_rtxremix_RemixBridge_setCrashDirectory(JNIEnv* env, jclass, jstring jDirectory)
{
    if (!jDirectory)
        return JNI_FALSE;
    const std::wstring directory = wideString(env, jDirectory);
    if (directory.empty() || directory.size() >= _countof(g_crashDir))
        return JNI_FALSE;
    wcscpy_s(g_crashDir, directory.c_str());
    return JNI_TRUE;
}

// ─── 生命周期 ───────────────────────────────────────────────────────

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_startup(JNIEnv*, jclass,
    jlong hwnd, jboolean disableSrgb, jboolean forceNoVkSwapchain,
    jboolean editorMode, jboolean combineGui, jboolean interopImage,
    jboolean useRemixOwnedChildWindow)
{
    if (!g_inited || !g_remix.Startup) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    remixapi_StartupInfo info = {};
    info.sType                         = REMIXAPI_STRUCT_TYPE_STARTUP_INFO;
    info.hwnd                          = (HWND)(uintptr_t)hwnd;
    info.disableSrgbConversionForOutput = disableSrgb;
    info.forceNoVkSwapchain            = forceNoVkSwapchain;
    info.editorModeEnabled             = editorMode;
    info.combineGuiInFinalColor        = combineGui;
    info.interopImage                  = interopImage;
    info.useRemixOwnedChildWindow      = useRemixOwnedChildWindow;
    return (jint)remixCall([&] { return g_remix.Startup(&info); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_shutdown(JNIEnv*, jclass)
{
    if (!g_inited || !g_remix.Shutdown) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    auto shutdown = g_remix.Shutdown;
    g_inited = false;
    uninstallCrashHandler();
    {
        std::lock_guard<std::mutex> lock(s_tracyMutex);
        s_tracyEnabled = false;
        resetTracyFunctionsLocked();
    }
    jint rc = (jint)remixCall([&] { return shutdown(); });
    if (g_remixDll) { FreeLibrary(g_remixDll); g_remixDll = nullptr; }
    memset(&g_remix, 0, sizeof(g_remix));
    return rc;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_submit(JNIEnv*, jclass,
    jint interopFlags)
{
    if (!g_inited || !g_remix.Submit) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    remixapi_SubmitInfo info = {};
    info.sType = REMIXAPI_STRUCT_TYPE_SUBMIT_INFO;
    info.interopFlags = (uint32_t)interopFlags;
    return (jint)remixCall([&] { return g_remix.Submit(&info); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_present(JNIEnv*, jclass, 
    jlong hwndOverride,
    jint skipVulkanSwapchain,
    jint interopFlipY,
    jlong clientDoneSemaphore_ValueToWait,
    jint disableCpuWaitForExternalSemaphores)
{
    if (!g_inited || !g_remix.Present) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    remixapi_PresentInfo info = {};
    info.sType        = REMIXAPI_STRUCT_TYPE_PRESENT_INFO;
    info.hwndOverride = (HWND)(uintptr_t)hwndOverride;
    info.skipVulkanSwapchain = (bool)skipVulkanSwapchain;
    info.interopFlipY = (bool)interopFlipY;
    info.clientDoneSemaphore_ValueToWait = (uint64_t)clientDoneSemaphore_ValueToWait;
    info.disableCpuWaitForExternalSemaphores = (bool)disableCpuWaitForExternalSemaphores;
    return (jint)remixCall([&] { return g_remix.Present(&info); });
}

// 在 Remix 调用保护范围内主动触发故障，验证崩溃报告去向。
// 默认将未映射的指针传给 DrawInstance。运行时在排入任何工作之前
// 就会在当前线程上读取指针，故障发生在 d3d9.dll 内，应由 Crashpad 接收。
// 设置 insideJvm 时改在 jvm.dll 中触发故障，保护层必须将其交给 HotSpot。
// 仅当未发生故障时返回。
JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_faultInRemixCall(JNIEnv* env, jclass, jboolean insideJvm)
{
    if (!g_inited || !g_remix.DrawInstance) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    const uintptr_t unmapped = 0x100;
    if (insideJvm)
        return remixCall([&] { return env->GetArrayLength((jarray)unmapped); });
    return (jint)remixCall([&] { return g_remix.DrawInstance((const remixapi_InstanceInfo*)unmapped); });
}

// 控制 Remix 调用保护层是否将运行时的致命故障转交其崩溃报告器。
// 默认开启，可在 initialize 之前调用。
JNIEXPORT void JNICALL
Java_com_nvidia_rtxremix_RemixBridge_setRemixFaultForwarding(JNIEnv*, jclass, jboolean enabled)
{
    InterlockedExchange(&g_forwardRemixFaults, enabled ? 1 : 0);
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_dxvkGetInteropInfo(JNIEnv* env, jclass, jobject jOutInteropInfo)
{
    if (!g_inited || !g_remix.dxvk_GetInteropInfo) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;

    remixapi_dxvk_InteropInfo info = {};
    remixapi_ErrorCode r = remixCall([&] { return g_remix.dxvk_GetInteropInfo(&info); });
    if (r != REMIXAPI_ERROR_CODE_SUCCESS) return (jint)r;

    // 获取 Java 互操作信息对象的类。
    jclass cls = env->GetObjectClass(jOutInteropInfo);
    if (cls == nullptr) {
        return REMIXAPI_ERROR_CODE_GET_PROC_ADDRESS_FAILURE;
    }

#define setJavaFieldInteropInfo(fieldName)                                     \
    if (!setJavaInstanceField(env, cls, jOutInteropInfo, #fieldName,            \
                              &info.fieldName)) {                              \
      return REMIXAPI_ERROR_CODE_GET_PROC_ADDRESS_FAILURE;                     \
    }

    // 设置 Java 互操作信息对象的字段。
    setJavaFieldInteropInfo(dxvkDoneSemaphore_Handle);
    setJavaFieldInteropInfo(dxvkDoneSemaphore_ValueToWait);
    setJavaFieldInteropInfo(clientDoneSemaphore_Handle);
    setJavaFieldInteropInfo(imageMemory_Handle);
    setJavaFieldInteropInfo(allocationSize);
    setJavaFieldInteropInfo(width);
    setJavaFieldInteropInfo(height);
    setJavaFieldInteropInfo(interopImageFormat);
    setJavaFieldInteropInfo(depthImageMemory_Handle);
    setJavaFieldInteropInfo(depthAllocationSize);
    setJavaFieldInteropInfo(depthWidth);
    setJavaFieldInteropInfo(depthHeight);
    setJavaFieldInteropInfo(interopDepthImageFormat);

    return (jint)r;
}


// ─── 材质 ───────────────────────────────────────────────────────────

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_createMaterial(JNIEnv*, jclass,
    jlong hash,
    jlong albedoTex, jlong normalTex, jlong tangentTex, jlong emissiveTex,
    jfloat emIntensity, jfloat emR, jfloat emG, jfloat emB,
    jint spriteRow, jint spriteCol, jint spriteFps,
    jint filterMode, jint wrapU, jint wrapV,
    jlong pNext)
{
    if (!g_inited || !g_remix.CreateMaterial) return 0;

    remixapi_MaterialInfo info = {};
    info.sType              = REMIXAPI_STRUCT_TYPE_MATERIAL_INFO;
    info.pNext              = (void*)(uintptr_t)pNext;
    info.hash               = (uint64_t)hash;
    info.albedoTexture      = (remixapi_TextureHandle)(uintptr_t)albedoTex;
    info.normalTexture      = (remixapi_TextureHandle)(uintptr_t)normalTex;
    info.tangentTexture     = (remixapi_TextureHandle)(uintptr_t)tangentTex;
    info.emissiveTexture    = (remixapi_TextureHandle)(uintptr_t)emissiveTex;
    info.emissiveIntensity  = emIntensity;
    info.emissiveColorConstant = { emR, emG, emB };
    info.spriteSheetRow     = (uint8_t)spriteRow;
    info.spriteSheetCol     = (uint8_t)spriteCol;
    info.spriteSheetFps     = (uint8_t)spriteFps;
    info.filterMode         = (uint8_t)filterMode;
    info.wrapModeU          = (uint8_t)wrapU;
    info.wrapModeV          = (uint8_t)wrapV;

    remixapi_MaterialHandle handle = nullptr;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.CreateMaterial(&info, &handle); });
    return (rc == REMIXAPI_ERROR_CODE_SUCCESS) ? (jlong)(uintptr_t)handle : 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_updateMaterial(JNIEnv*, jclass,
    jlong h, jlong hash,
    jlong albedoTex, jlong normalTex, jlong tangentTex, jlong emissiveTex,
    jfloat emIntensity, jfloat emR, jfloat emG, jfloat emB,
    jint spriteRow, jint spriteCol, jint spriteFps,
    jint filterMode, jint wrapU, jint wrapV,
    jlong pNext)
{
    if (!g_inited || !g_remix.UpdateMaterial) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;

    remixapi_MaterialInfo info = {};
    info.sType              = REMIXAPI_STRUCT_TYPE_MATERIAL_INFO;
    info.pNext              = (void*)(uintptr_t)pNext;
    info.hash               = (uint64_t)hash;
    info.albedoTexture      = (remixapi_TextureHandle)(uintptr_t)albedoTex;
    info.normalTexture      = (remixapi_TextureHandle)(uintptr_t)normalTex;
    info.tangentTexture     = (remixapi_TextureHandle)(uintptr_t)tangentTex;
    info.emissiveTexture    = (remixapi_TextureHandle)(uintptr_t)emissiveTex;
    info.emissiveIntensity  = emIntensity;
    info.emissiveColorConstant = { emR, emG, emB };
    info.spriteSheetRow     = (uint8_t)spriteRow;
    info.spriteSheetCol     = (uint8_t)spriteCol;
    info.spriteSheetFps     = (uint8_t)spriteFps;
    info.filterMode         = (uint8_t)filterMode;
    info.wrapModeU          = (uint8_t)wrapU;
    info.wrapModeV          = (uint8_t)wrapV;

    return (jint)remixCall([&] { return g_remix.UpdateMaterial(
        (remixapi_MaterialHandle)(uintptr_t)h, &info); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_destroyMaterial(JNIEnv*, jclass, jlong h)
{
    if (!g_inited || !g_remix.DestroyMaterial) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    return (jint)remixCall([&] { return g_remix.DestroyMaterial((remixapi_MaterialHandle)(uintptr_t)h); });
}

// ─── 纹理 ───────────────────────────────────────────────────────────

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_createTextureFromMemory(JNIEnv* env, jclass,
    jlong hash, jobject pixelData, jint width, jint height, jint format, jint purpose)
{
    if (!g_inited || !g_remix.CreateTextureFromMemory) return 0;

    remixapi_TextureFromMemoryInfo info = {};
    info.sType     = REMIXAPI_STRUCT_TYPE_TEXTURE_FROM_MEMORY_INFO;
    info.hash      = (uint64_t)hash;
    info.pixelData = (const uint8_t*)env->GetDirectBufferAddress(pixelData);
    info.width     = (uint32_t)width;
    info.height    = (uint32_t)height;
    info.format    = (remixapi_ImageFormat)format;
    info.purpose   = (remixapi_TexturePurpose)purpose;

    remixapi_TextureHandle handle = nullptr;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.CreateTextureFromMemory(&info, &handle); });
    return (rc == REMIXAPI_ERROR_CODE_SUCCESS) ? (jlong)(uintptr_t)handle : 0;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_createTextureFromFile(JNIEnv* env, jclass, jstring jPath)
{
    if (!g_inited || !g_remix.CreateTextureFromFile) return 0;

    const char* utf8 = env->GetStringUTFChars(jPath, nullptr);
    int wlen = MultiByteToWideChar(CP_UTF8, 0, utf8, -1, nullptr, 0);
    wchar_t* wpath = (wchar_t*)_alloca(wlen * sizeof(wchar_t));
    MultiByteToWideChar(CP_UTF8, 0, utf8, -1, wpath, wlen);
    env->ReleaseStringUTFChars(jPath, utf8);

    remixapi_TextureHandle handle = nullptr;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.CreateTextureFromFile(wpath, &handle); });
    return (rc == REMIXAPI_ERROR_CODE_SUCCESS) ? (jlong)(uintptr_t)handle : 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_destroyTexture(JNIEnv*, jclass, jlong h)
{
    if (!g_inited || !g_remix.DestroyTexture) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    return (jint)remixCall([&] { return g_remix.DestroyTexture((remixapi_TextureHandle)(uintptr_t)h); });
}

// 返回指定 remixapi_ImageFormat 每个像素占用的字节数，
// 无法识别的格式返回 0。此表与 DXVK 侧 textureBytesPerPixel
// 辅助函数一致，扩充格式枚举时须同步更新。
static uint32_t bytesPerPixel(remixapi_ImageFormat fmt) {
    switch (fmt) {
        case REMIXAPI_IMAGE_FORMAT_RGBA8_UNORM:
        case REMIXAPI_IMAGE_FORMAT_RGBA8_SRGB:
        case REMIXAPI_IMAGE_FORMAT_BGRA8_UNORM:
        case REMIXAPI_IMAGE_FORMAT_BGRA8_SRGB:   return 4;
        case REMIXAPI_IMAGE_FORMAT_R8_UNORM:     return 1;
        case REMIXAPI_IMAGE_FORMAT_RG8_UNORM:    return 2;
        case REMIXAPI_IMAGE_FORMAT_RGBA16_SFLOAT: return 8;
        case REMIXAPI_IMAGE_FORMAT_RGBA32_SFLOAT: return 16;
        default: return 0;
    }
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_updateTextureFromMemory(JNIEnv* env, jclass,
    jlongArray jHandles,
    jintArray jEntryPatchCounts,
    jintArray jDstXs, jintArray jDstYs,
    jintArray jWidths, jintArray jHeights,
    jobjectArray jPixelBuffers,
    jintArray jRowPitches, jintArray jFormats)
{
    if (!g_inited) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    // 初始化流程在此指针为空时已经会失败，
    // 这里再次检查，确保虚函数表中的空条目
    // 不会导致纹理更新被悄然丢弃。
    if (!g_remix.UpdateTextureFromMemory) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    if (!jHandles || !jEntryPatchCounts ||
        !jDstXs || !jDstYs || !jWidths || !jHeights ||
        !jPixelBuffers || !jRowPitches || !jFormats) {
        return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
    }

    jsize entryCount = env->GetArrayLength(jHandles);
    if (entryCount <= 0 ||
        env->GetArrayLength(jEntryPatchCounts) != entryCount) {
        return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
    }

    std::vector<jlong> handles((size_t)entryCount);
    std::vector<jint>  entryPatchCounts((size_t)entryCount);
    env->GetLongArrayRegion(jHandles, 0, entryCount, handles.data());
    env->GetIntArrayRegion(jEntryPatchCounts, 0, entryCount, entryPatchCounts.data());

    // 拒绝没有补丁的条目，并计算展平后的补丁总数。
    // 先用 64 位整数累加，再与 INT32_MAX 比较，
    // 避免调用方的异常输入导致中间结果溢出。
    uint64_t totalPatches64 = 0;
    for (jsize e = 0; e < entryCount; e++) {
        if (!handles[(size_t)e] || entryPatchCounts[(size_t)e] <= 0) {
            return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
        }
        totalPatches64 += (uint64_t)(uint32_t)entryPatchCounts[(size_t)e];
        if (totalPatches64 > (uint64_t)INT32_MAX) {
            return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
        }
    }
    jsize totalPatches = (jsize)totalPatches64;

    if (env->GetArrayLength(jDstXs) != totalPatches ||
        env->GetArrayLength(jDstYs) != totalPatches ||
        env->GetArrayLength(jWidths) != totalPatches ||
        env->GetArrayLength(jHeights) != totalPatches ||
        env->GetArrayLength(jPixelBuffers) != totalPatches ||
        env->GetArrayLength(jRowPitches) != totalPatches ||
        env->GetArrayLength(jFormats) != totalPatches) {
        return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
    }

    std::vector<jint> dstXs(totalPatches), dstYs(totalPatches),
        widths(totalPatches), heights(totalPatches),
        rowPitches(totalPatches), formats(totalPatches);
    env->GetIntArrayRegion(jDstXs, 0, totalPatches, dstXs.data());
    env->GetIntArrayRegion(jDstYs, 0, totalPatches, dstYs.data());
    env->GetIntArrayRegion(jWidths, 0, totalPatches, widths.data());
    env->GetIntArrayRegion(jHeights, 0, totalPatches, heights.data());
    env->GetIntArrayRegion(jRowPitches, 0, totalPatches, rowPitches.data());
    env->GetIntArrayRegion(jFormats, 0, totalPatches, formats.data());

    // 限制单个维度的最大值，避免计算宽度与每像素字节数之积时发生 uint32 溢出。
    // 每像素最多 16 字节，因此 65535×16 = 1,048,560，
    // 远小于 INT_MAX，且这一尺寸上限已经远大于
    // 正常动态纹理补丁的尺寸。
    static constexpr jint kMaxDim = 65535;

    // 预先扫描所有补丁并统一放入一个展平向量。提前逐项验证，
    // 使任一条目无效时都能在发起原生调用前中止整个批次，
    // 避免只提交了部分补丁。
    std::vector<remixapi_TexturePatch> patches((size_t)totalPatches);
    for (jsize i = 0; i < totalPatches; i++) {
        // 拒绝负坐标、非正尺寸和过大的尺寸。
        // Java 的 int 有符号，将负值转换为 uint32_t 会得到极大的
        // 无符号数，原生层无法再合理验证原值。
        if (dstXs[(size_t)i] < 0 || dstYs[(size_t)i] < 0 ||
            widths[(size_t)i] <= 0 || heights[(size_t)i] <= 0 ||
            widths[(size_t)i] > kMaxDim || heights[(size_t)i] > kMaxDim ||
            rowPitches[(size_t)i] < 0) {
            return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
        }

        uint32_t bpp = bytesPerPixel((remixapi_ImageFormat)formats[(size_t)i]);
        if (bpp == 0) {
            return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
        }

        // 使用 64 位整数计算行大小以避免溢出，
        // 随后验证它在后续比较所用的有符号整数范围内。
        uint64_t rowBytes = (uint64_t)(uint32_t)widths[(size_t)i] * (uint64_t)bpp;
        if (rowBytes > (uint64_t)INT32_MAX) {
            return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
        }
        // rowPitch 至少要能容纳一整行像素数据。
        if ((uint64_t)(uint32_t)rowPitches[(size_t)i] < rowBytes) {
            return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
        }

        jobject pixelBuffer = env->GetObjectArrayElement(jPixelBuffers, i);
        if (!pixelBuffer) {
            return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
        }

        void* pixelData = env->GetDirectBufferAddress(pixelBuffer);
        jlong bufCapacity = env->GetDirectBufferCapacity(pixelBuffer);
        env->DeleteLocalRef(pixelBuffer);
        if (!pixelData || bufCapacity < 0) {
            return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
        }

        // 所需字节数为前 height - 1 行的完整行跨度与最后一行实际像素字节数之和。
        // 末行不必补齐到 rowPitch。
        uint64_t requiredBytes =
            (uint64_t)((uint32_t)heights[(size_t)i] - 1u) *
                (uint64_t)(uint32_t)rowPitches[(size_t)i] +
            rowBytes;
        if ((uint64_t)bufCapacity < requiredBytes) {
            return REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
        }

        remixapi_TexturePatch& patch = patches[(size_t)i];
        patch.dstX = (uint32_t)dstXs[(size_t)i];
        patch.dstY = (uint32_t)dstYs[(size_t)i];
        patch.width = (uint32_t)widths[(size_t)i];
        patch.height = (uint32_t)heights[(size_t)i];
        patch.pixelData = (const uint8_t*)pixelData;
        patch.rowPitch = (uint32_t)rowPitches[(size_t)i];
        patch.format = (remixapi_ImageFormat)formats[(size_t)i];
    }

    // 按条目将展平的 patches[] 缓冲区划分为多个子区间。
    // 条目指针直接引用 patches[]，不额外复制，因此该数组
    // 必须在整个原生调用期间保持有效，当前作用域满足这一条件。
    std::vector<remixapi_TextureBatchEntry> entries((size_t)entryCount);
    size_t flat = 0;
    for (jsize e = 0; e < entryCount; e++) {
        remixapi_TextureBatchEntry& entry = entries[(size_t)e];
        entry.handle = (remixapi_TextureHandle)(uintptr_t)handles[(size_t)e];
        entry.patchCount = (uint32_t)entryPatchCounts[(size_t)e];
        entry.patches = patches.data() + flat;
        flat += (size_t)entryPatchCounts[(size_t)e];
    }

    remixapi_TexturePatchInfo info = {};
    info.sType = REMIXAPI_STRUCT_TYPE_TEXTURE_PATCH_INFO;
    info.entryCount = (uint32_t)entryCount;
    info.entries = entries.data();
    return (jint)remixCall([&] { return g_remix.UpdateTextureFromMemory(&info); });
}

// ─── 网格 ───────────────────────────────────────────────────────────

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_createMesh(JNIEnv* env, jclass,
    jlong hash, jint surfaceCount,
    jobjectArray vertexBuffers, jintArray vertexCounts,
    jobjectArray indexBuffers, jintArray indexCounts,
    jlongArray materialHandles,
    jintArray flags,
    jintArray bonesPerVertex,
    jobjectArray blendWeightBuffers, jintArray blendWeightCounts,
    jobjectArray blendIndexBuffers, jintArray blendIndexCounts)
{
    if (!g_inited || !g_remix.CreateMesh) return 0;

    remixapi_MeshInfoSurfaceTriangles stackBuf[MAX_STACK_SURFACES];
    remixapi_MeshInfoSurfaceTriangles* surfs = buildSurfaces(
        env, surfaceCount,
        vertexBuffers, vertexCounts, indexBuffers, indexCounts,
        materialHandles, flags, bonesPerVertex,
        blendWeightBuffers, blendWeightCounts, blendIndexBuffers, blendIndexCounts,
        stackBuf);

    remixapi_MeshInfo info = {};
    info.sType          = REMIXAPI_STRUCT_TYPE_MESH_INFO;
    info.hash           = (uint64_t)hash;
    info.surfaces_values = surfs;
    info.surfaces_count = (uint32_t)surfaceCount;

    remixapi_MeshHandle handle = nullptr;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.CreateMesh(&info, &handle); });

    freeSurfaces(surfs, stackBuf);
    return (rc == REMIXAPI_ERROR_CODE_SUCCESS) ? (jlong)(uintptr_t)handle : 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_destroyMesh(JNIEnv*, jclass, jlong h)
{
    if (!g_inited || !g_remix.DestroyMesh) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    return (jint)remixCall([&] { return g_remix.DestroyMesh((remixapi_MeshHandle)(uintptr_t)h); });
}

// ─── 相机 ───────────────────────────────────────────────────────────

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_setupCamera(JNIEnv* env, jclass,
    jint type, jfloatArray jView, jfloatArray jProj, jlong pNext)
{
    if (!g_inited || !g_remix.SetupCamera) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;

    remixapi_CameraInfo info = {};
    info.sType = REMIXAPI_STRUCT_TYPE_CAMERA_INFO;
    info.pNext = (void*)(uintptr_t)pNext;
    info.type  = (remixapi_CameraType)type;

    jfloat* v = (jfloat*)env->GetPrimitiveArrayCritical(jView, nullptr);
    memcpy(&info.view, v, 16 * sizeof(float));
    env->ReleasePrimitiveArrayCritical(jView, v, JNI_ABORT);

    jfloat* p = (jfloat*)env->GetPrimitiveArrayCritical(jProj, nullptr);
    memcpy(&info.projection, p, 16 * sizeof(float));
    env->ReleasePrimitiveArrayCritical(jProj, p, JNI_ABORT);

    return (jint)remixCall([&] { return g_remix.SetupCamera(&info); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_setCameraMediumMaterial(JNIEnv*, jclass, jlong materialHandle)
{
    if (!g_inited || !g_remix.SetCameraMediumMaterial) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;

    remixapi_CameraMediumInfo info = {};
    info.sType = REMIXAPI_STRUCT_TYPE_CAMERA_MEDIUM_INFO;
    info.medium = (remixapi_MaterialHandle)(uintptr_t)materialHandle;

    return (jint)remixCall([&] { return g_remix.SetCameraMediumMaterial(&info); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_setWorldOrigin(JNIEnv*, jclass, jdouble x, jdouble y, jdouble z)
{
    if (!g_inited || !g_remix.SetWorldOrigin) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;

    remixapi_WorldOriginInfo info = remixapi_WorldOriginInfo_init();
    info.origin.x = x;
    info.origin.y = y;
    info.origin.z = z;

    return (jint)remixCall([&] { return g_remix.SetWorldOrigin(&info); });
}

// ─── 实例 ───────────────────────────────────────────────────────────

static void fillInstanceInfo(JNIEnv* env, remixapi_InstanceInfo& info,
    jlong meshHandle, jfloatArray jTransform, jint categoryFlags,
    jint doubleSided, jlong pNext)
{
    memset(&info, 0, sizeof(info));
    info.sType         = REMIXAPI_STRUCT_TYPE_INSTANCE_INFO;
    info.pNext         = (void*)(uintptr_t)pNext;
    info.categoryFlags = (uint32_t)categoryFlags;
    info.mesh          = (remixapi_MeshHandle)(uintptr_t)meshHandle;
    info.doubleSided   = (uint32_t)doubleSided;

    jfloat* t = (jfloat*)env->GetPrimitiveArrayCritical(jTransform, nullptr);
    memcpy(&info.transform, t, 12 * sizeof(float));
    env->ReleasePrimitiveArrayCritical(jTransform, t, JNI_ABORT);
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_drawInstance(JNIEnv* env, jclass,
    jlong meshHandle, jfloatArray jTransform, jint categoryFlags,
    jint doubleSided, jlong pNext)
{
    if (!g_inited || !g_remix.DrawInstance) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;

    remixapi_InstanceInfo info;
    fillInstanceInfo(env, info, meshHandle, jTransform, categoryFlags,
                     doubleSided, pNext);
    return (jint)remixCall([&] { return g_remix.DrawInstance(&info); });
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_sceneInstanceAdd(JNIEnv* env, jclass,
    jlong meshHandle, jfloatArray jTransform, jint categoryFlags,
    jint doubleSided, jlong pNext)
{
    if (!g_inited || !g_remix.SceneInstanceAdd) return 0;

    remixapi_InstanceInfo info;
    fillInstanceInfo(env, info, meshHandle, jTransform, categoryFlags,
                     doubleSided, pNext);

    remixapi_SceneInstanceHandle handle = nullptr;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.SceneInstanceAdd(&info, &handle); });
    return (rc == REMIXAPI_ERROR_CODE_SUCCESS) ? (jlong)(uintptr_t)handle : 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_sceneInstanceUpdate(JNIEnv* env, jclass,
    jlong sceneInstanceHandle, jlong meshHandle, jfloatArray jTransform,
    jint categoryFlags, jint doubleSided, jlong pNext)
{
    if (!g_inited || !g_remix.SceneInstanceUpdate) {
        return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    }

    remixapi_InstanceInfo info;
    fillInstanceInfo(env, info, meshHandle, jTransform, categoryFlags,
                     doubleSided, pNext);
    return (jint)remixCall([&] { return g_remix.SceneInstanceUpdate(
        (remixapi_SceneInstanceHandle)(uintptr_t)sceneInstanceHandle, &info); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_sceneInstanceRemove(JNIEnv*, jclass,
    jlong sceneInstanceHandle)
{
    if (!g_inited || !g_remix.SceneInstanceRemove) {
        return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    }
    return (jint)remixCall([&] { return g_remix.SceneInstanceRemove(
        (remixapi_SceneInstanceHandle)(uintptr_t)sceneInstanceHandle); });
}

// ─── 灯光 ───────────────────────────────────────────────────────────

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_createLight(JNIEnv*, jclass,
    jlong hash, jfloat radR, jfloat radG, jfloat radB, jlong pNext)
{
    if (!g_inited || !g_remix.CreateLight) return 0;

    remixapi_LightInfo info = {};
    info.sType    = REMIXAPI_STRUCT_TYPE_LIGHT_INFO;
    info.pNext    = (void*)(uintptr_t)pNext;
    info.hash     = (uint64_t)hash;
    info.radiance = { radR, radG, radB };

    remixapi_LightHandle handle = nullptr;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.CreateLight(&info, &handle); });
    return (rc == REMIXAPI_ERROR_CODE_SUCCESS) ? (jlong)(uintptr_t)handle : 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_destroyLight(JNIEnv*, jclass, jlong h)
{
    if (!g_inited || !g_remix.DestroyLight) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    return (jint)remixCall([&] { return g_remix.DestroyLight((remixapi_LightHandle)(uintptr_t)h); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_drawLightInstance(JNIEnv*, jclass, jlong h)
{
    if (!g_inited || !g_remix.DrawLightInstance) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    return (jint)remixCall([&] { return g_remix.DrawLightInstance((remixapi_LightHandle)(uintptr_t)h); });
}

// ─── 配置 ───────────────────────────────────────────────────────────

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_setConfigVariable(JNIEnv* env, jclass,
    jstring jKey, jstring jValue)
{
    if (!g_inited || !g_remix.SetConfigVariable) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    const char* key   = env->GetStringUTFChars(jKey, nullptr);
    const char* value = env->GetStringUTFChars(jValue, nullptr);
    jint rc = (jint)remixCall([&] { return g_remix.SetConfigVariable(key, value); });
    env->ReleaseStringUTFChars(jKey, key);
    env->ReleaseStringUTFChars(jValue, value);
    return rc;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_getConfigVariableResolved(JNIEnv* env, jclass,
    jstring jKey, jbyteArray jValue)
{
    if (!g_inited || !g_remix.GetConfigVariableResolved) return -REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    if (!jKey) return -REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS;
    const char* key = env->GetStringUTFChars(jKey, nullptr);
    jbyte* value = jValue ? env->GetByteArrayElements(jValue, nullptr) : nullptr;
    remixapi_ConfigVariableResolvedInfo info = remixapi_ConfigVariableResolvedInfo_init();
    info.key = key;
    info.value = (char*)value;
    info.valueSize = jValue ? (uint32_t)env->GetArrayLength(jValue) : 0;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.GetConfigVariableResolved(&info); });
    if (value) {
        env->ReleaseByteArrayElements(jValue, value,
            rc == REMIXAPI_ERROR_CODE_SUCCESS ? 0 : JNI_ABORT);
    }
    env->ReleaseStringUTFChars(jKey, key);
    // 直接返回大小，省去输出数组，逐帧读取时无需分配内存。
    if (rc == REMIXAPI_ERROR_CODE_SUCCESS || rc == REMIXAPI_ERROR_CODE_BUFFER_TOO_SMALL) {
        return (jint)info.valueSize;
    }
    return -(jint)rc;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_acquireConfigLayer(JNIEnv* env, jclass,
    jstring jPath, jfloat priority, jfloat blendThreshold)
{
    if (!g_inited || !g_remix.AcquireConfigLayer) return 0;
    const char* path = env->GetStringUTFChars(jPath, nullptr);
    remixapi_ConfigLayerHandle handle = nullptr;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.AcquireConfigLayer(
        path, (float)priority, (float)blendThreshold, &handle); });
    env->ReleaseStringUTFChars(jPath, path);
    return (rc == REMIXAPI_ERROR_CODE_SUCCESS) ? (jlong)(uintptr_t)handle : 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_setConfigLayerBlending(JNIEnv*, jclass,
    jlong handle, jfloat strength, jfloat blendThreshold)
{
    if (!g_inited || !g_remix.SetConfigLayerBlending) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    return (jint)remixCall([&] { return g_remix.SetConfigLayerBlending(
        (remixapi_ConfigLayerHandle)(uintptr_t)handle,
        (float)strength,
        (float)blendThreshold); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_releaseConfigLayer(JNIEnv*, jclass, jlong handle)
{
    if (!g_inited || !g_remix.ReleaseConfigLayer) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    return (jint)remixCall([&] { return g_remix.ReleaseConfigLayer((remixapi_ConfigLayerHandle)(uintptr_t)handle); });
}

/** @return 运行时提供配置层 API（版本至少为 0.9.0）时返回 JNI_TRUE */
JNIEXPORT jboolean JNICALL
Java_com_nvidia_rtxremix_RemixBridge_isConfigLayersSupported(JNIEnv*, jclass)
{
    return (g_inited
        && g_remix.AcquireConfigLayer
        && g_remix.SetConfigLayerBlending
        && g_remix.ReleaseConfigLayer) ? JNI_TRUE : JNI_FALSE;
}

// ─── DXVK 互操作 ────────────────────────────────────────────────────

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_dxvkCreateD3D9(JNIEnv*, jclass, jboolean editorMode)
{
    if (!g_inited || !g_remix.dxvk_CreateD3D9) return 0;
    IDirect3D9Ex* pD3D9 = nullptr;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.dxvk_CreateD3D9(editorMode ? 1 : 0, &pD3D9); });
    return (rc == REMIXAPI_ERROR_CODE_SUCCESS) ? (jlong)(uintptr_t)pD3D9 : 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_dxvkRegisterD3D9Device(JNIEnv*, jclass, jlong device)
{
    if (!g_inited || !g_remix.dxvk_RegisterD3D9Device) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    return (jint)remixCall([&] { return g_remix.dxvk_RegisterD3D9Device((IDirect3DDevice9Ex*)(uintptr_t)device); });
}

JNIEXPORT jlongArray JNICALL
Java_com_nvidia_rtxremix_RemixBridge_dxvkGetExternalSwapchain(JNIEnv* env, jclass)
{
    if (!g_inited || !g_remix.dxvk_GetExternalSwapchain) return nullptr;
    uint64_t vkImage = 0, semDone = 0, semResume = 0;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.dxvk_GetExternalSwapchain(&vkImage, &semDone, &semResume); });
    if (rc != REMIXAPI_ERROR_CODE_SUCCESS) return nullptr;

    jlongArray arr = env->NewLongArray(3);
    jlong vals[3] = { (jlong)vkImage, (jlong)semDone, (jlong)semResume };
    env->SetLongArrayRegion(arr, 0, 3, vals);
    return arr;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_dxvkGetVkImage(JNIEnv*, jclass, jlong surface)
{
    if (!g_inited || !g_remix.dxvk_GetVkImage) return 0;
    uint64_t vkImage = 0;
    remixapi_ErrorCode rc = remixCall([&] { return g_remix.dxvk_GetVkImage(
        (IDirect3DSurface9*)(uintptr_t)surface, &vkImage); });
    return (rc == REMIXAPI_ERROR_CODE_SUCCESS) ? (jlong)vkImage : 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_dxvkCopyRenderingOutput(JNIEnv*, jclass,
    jlong surface, jint type)
{
    if (!g_inited || !g_remix.dxvk_CopyRenderingOutput) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    return (jint)remixCall([&] { return g_remix.dxvk_CopyRenderingOutput(
        (IDirect3DSurface9*)(uintptr_t)surface,
        (remixapi_dxvk_CopyRenderingOutputType)type); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_dxvkSetDefaultOutput(JNIEnv*, jclass,
    jint type, jfloat r, jfloat g, jfloat b, jfloat a)
{
    if (!g_inited || !g_remix.dxvk_SetDefaultOutput) return REMIXAPI_ERROR_CODE_NOT_INITIALIZED;
    remixapi_Float4D color = { r, g, b, a };
    return (jint)remixCall([&] { return g_remix.dxvk_SetDefaultOutput(
        (remixapi_dxvk_CopyRenderingOutputType)type, &color); });
}

// ─── D3D9 COM 辅助函数 ─────────────────────────────────────────────────
// 在 C++ 层实现 D3D9Device.java 中对应的虚函数表调用。

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_d3d9CreateDevice(JNIEnv*, jclass,
    jlong pD3D9ExJ, jlong hwndJ, jint width, jint height)
{
    auto pD3D9Ex = (IDirect3D9Ex*)(uintptr_t)pD3D9ExJ;
    HWND hwnd    = (HWND)(uintptr_t)hwndJ;

    // 在栈上构造 D3DPRESENT_PARAMETERS。
    struct {
        UINT  BackBufferWidth;
        UINT  BackBufferHeight;
        UINT  BackBufferFormat;       // 未知格式 D3DFMT_UNKNOWN = 0。
        UINT  BackBufferCount;
        UINT  MultiSampleType;        // 无多重采样 D3DMULTISAMPLE_NONE = 0。
        DWORD MultiSampleQuality;
        UINT  SwapEffect;             // 丢弃式交换 D3DSWAPEFFECT_DISCARD = 1。
        HWND  hDeviceWindow;
        BOOL  Windowed;
        BOOL  EnableAutoDepthStencil;
        UINT  AutoDepthStencilFormat;
        DWORD Flags;
        UINT  FullScreen_RefreshRateInHz;
        UINT  PresentationInterval;
    } pp = {};
    pp.BackBufferWidth  = (UINT)width;
    pp.BackBufferHeight = (UINT)height;
    pp.SwapEffect       = 1; // 丢弃式交换 D3DSWAPEFFECT_DISCARD。
    pp.hDeviceWindow    = hwnd;
    pp.Windowed         = TRUE;

    DWORD behaviorFlags = 0x04 /* 启用多线程 MULTITHREADED。 */ | 0x20 /* 软件顶点处理 SOFTWARE_VP。 */ | 0x800 /* 禁止修改窗口 NOWINDOWCHANGES。 */;

    // IDirect3D9Ex 虚函数表第 20 号槽位为 CreateDeviceEx。
    void** vtable = *(void***)pD3D9Ex;
    typedef HRESULT(__stdcall* PFN_CreateDeviceEx)(
        IDirect3D9Ex*, UINT, UINT, HWND, DWORD, void*, void*, void**);
    auto pfnCreate = (PFN_CreateDeviceEx)vtable[20];

    IDirect3DDevice9Ex* pDevice = nullptr;
    HRESULT hr = remixCall([&] {
        return pfnCreate(pD3D9Ex, 0, 1/* 硬件抽象层 HAL。 */, nullptr, behaviorFlags, &pp, nullptr, (void**)&pDevice);
    });
    return (SUCCEEDED(hr) && pDevice) ? (jlong)(uintptr_t)pDevice : 0;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_d3d9CreateRenderTarget(JNIEnv*, jclass,
    jlong pDeviceJ, jint width, jint height, jint format)
{
    auto pDevice = (IDirect3DDevice9Ex*)(uintptr_t)pDeviceJ;
    void** vtable = *(void***)pDevice;

    // IDirect3DDevice9 虚函数表第 28 号槽位为 CreateRenderTarget。
    typedef HRESULT(__stdcall* PFN_CreateRT)(
        IDirect3DDevice9Ex*, UINT, UINT, UINT, UINT, DWORD, BOOL, void**, void*);
    auto pfnCreateRT = (PFN_CreateRT)vtable[28];

    IDirect3DSurface9* pSurface = nullptr;
    HRESULT hr = remixCall([&] {
        return pfnCreateRT(pDevice, (UINT)width, (UINT)height,
                           (UINT)format, 0/* 不启用多重采样（NONE）。 */, 0, FALSE,
                           (void**)&pSurface, nullptr);
    });
    return (SUCCEEDED(hr) && pSurface) ? (jlong)(uintptr_t)pSurface : 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_d3d9Reset(JNIEnv*, jclass,
    jlong pDeviceJ, jint width, jint height)
{
    auto pDevice = (IDirect3DDevice9Ex*)(uintptr_t)pDeviceJ;
    void** vtable = *(void***)pDevice;

    struct {
        UINT  BackBufferWidth;
        UINT  BackBufferHeight;
        UINT  BackBufferFormat;
        UINT  BackBufferCount;
        UINT  MultiSampleType;
        DWORD MultiSampleQuality;
        UINT  SwapEffect;
        HWND  hDeviceWindow;
        BOOL  Windowed;
        BOOL  EnableAutoDepthStencil;
        UINT  AutoDepthStencilFormat;
        DWORD Flags;
        UINT  FullScreen_RefreshRateInHz;
        UINT  PresentationInterval;
    } pp = {};
    pp.BackBufferWidth  = (UINT)width;
    pp.BackBufferHeight = (UINT)height;
    pp.BackBufferFormat = 22; // 像素格式 D3DFMT_X8R8G8B8。
    pp.BackBufferCount  = 1;
    pp.SwapEffect       = 1;
    pp.Windowed         = TRUE;

    // 虚函数表第 16 号槽位为 Reset。
    typedef HRESULT(__stdcall* PFN_Reset)(IDirect3DDevice9Ex*, void*);
    auto pfnReset = (PFN_Reset)vtable[16];
    return (jint)remixCall([&] { return pfnReset(pDevice, &pp); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_d3d9Present(JNIEnv*, jclass, jlong pDeviceJ)
{
    auto pDevice = (IDirect3DDevice9Ex*)(uintptr_t)pDeviceJ;
    void** vtable = *(void***)pDevice;
    // 虚函数表第 17 号槽位为 Present。
    typedef HRESULT(__stdcall* PFN_Present)(IDirect3DDevice9Ex*, void*, void*, HWND, void*);
    auto pfnPresent = (PFN_Present)vtable[17];
    return (jint)remixCall([&] { return pfnPresent(pDevice, nullptr, nullptr, nullptr, nullptr); });
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_d3d9Release(JNIEnv*, jclass, jlong comPtr)
{
    if (comPtr == 0) return 0;
    auto pUnk = (IUnknown*)(uintptr_t)comPtr;
    void** vtable = *(void***)pUnk;
    // IUnknown 虚函数表第 2 号槽位为 Release。
    typedef ULONG(__stdcall* PFN_Release)(IUnknown*);
    auto pfnRelease = (PFN_Release)vtable[2];
    return (jint)remixCall([&] { return pfnRelease(pUnk); });
}

// ─── 分配扩展 ─────────────────────────────────────────────────────────

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocOpaqueExt(JNIEnv*, jclass,
    jlong roughTex, jlong metalTex, jfloat anisotropy,
    jfloat albR, jfloat albG, jfloat albB,
    jfloat opacity, jfloat roughness, jfloat metallic,
    jboolean hasThinFilm, jfloat thinFilmThickness, jboolean alphaIsThinFilm,
    jlong heightTex, jfloat displaceIn,
    jboolean useDrawCallAlpha,
    jboolean hasBlendType, jint blendType, jboolean invertedBlend,
    jint alphaTestType, jint alphaRefValue, jfloat displaceOut,
    jlong chainNext)
{
    auto* ext = new remixapi_MaterialInfoOpaqueEXT{};
    ext->sType                      = REMIXAPI_STRUCT_TYPE_MATERIAL_INFO_OPAQUE_EXT;
    ext->pNext                      = (void*)(uintptr_t)chainNext;
    ext->roughnessTexture           = (remixapi_TextureHandle)(uintptr_t)roughTex;
    ext->metallicTexture            = (remixapi_TextureHandle)(uintptr_t)metalTex;
    ext->anisotropy                 = anisotropy;
    ext->albedoConstant             = { albR, albG, albB };
    ext->opacityConstant            = opacity;
    ext->roughnessConstant          = roughness;
    ext->metallicConstant           = metallic;
    ext->thinFilmThickness_hasvalue = hasThinFilm ? 1u : 0u;
    ext->thinFilmThickness_value    = thinFilmThickness;
    ext->alphaIsThinFilmThickness   = alphaIsThinFilm ? 1u : 0u;
    ext->heightTexture              = (remixapi_TextureHandle)(uintptr_t)heightTex;
    ext->displaceIn                 = displaceIn;
    ext->useDrawCallAlphaState      = useDrawCallAlpha ? 1u : 0u;
    ext->blendType_hasvalue         = hasBlendType ? 1u : 0u;
    ext->blendType_value            = blendType;
    ext->invertedBlend              = invertedBlend ? 1u : 0u;
    ext->alphaTestType              = alphaTestType;
    ext->alphaReferenceValue        = (uint8_t)alphaRefValue;
    ext->displaceOut                = displaceOut;
    // 所有材质均启用 DLSS NR。
    ext->enableDlssControlMask             = 1u;
    ext->dlssControlMaskIntensity          = 1.0f;
    ext->dlssControlMaskToneStrength       = 0.3f;
    ext->dlssControlMaskStructuralStrength = 0.7f;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocOpaqueSubsurfaceExt(JNIEnv*, jclass,
    jlong transTex, jlong thickTex, jlong ssaTex,
    jfloat transR, jfloat transG, jfloat transB,
    jfloat measDist,
    jfloat ssaR, jfloat ssaG, jfloat ssaB,
    jfloat volAniso, jboolean diffProfile,
    jfloat radR, jfloat radG, jfloat radB,
    jfloat radScale, jfloat maxSampleRad,
    jlong radTex,
    jlong chainNext)
{
    auto* ext = new remixapi_MaterialInfoOpaqueSubsurfaceEXT{};
    ext->sType                                = REMIXAPI_STRUCT_TYPE_MATERIAL_INFO_OPAQUE_SUBSURFACE_EXT;
    ext->pNext                                = (void*)(uintptr_t)chainNext;
    ext->subsurfaceTransmittanceTexture       = (remixapi_TextureHandle)(uintptr_t)transTex;
    ext->subsurfaceThicknessTexture           = (remixapi_TextureHandle)(uintptr_t)thickTex;
    ext->subsurfaceSingleScatteringAlbedoTexture = (remixapi_TextureHandle)(uintptr_t)ssaTex;
    ext->subsurfaceTransmittanceColor         = { transR, transG, transB };
    ext->subsurfaceMeasurementDistance         = measDist;
    ext->subsurfaceSingleScatteringAlbedo     = { ssaR, ssaG, ssaB };
    ext->subsurfaceVolumetricAnisotropy       = volAniso;
    ext->subsurfaceDiffusionProfile           = diffProfile ? 1u : 0u;
    ext->subsurfaceRadius                     = { radR, radG, radB };
    ext->subsurfaceRadiusScale                = radScale;
    ext->subsurfaceMaxSampleRadius            = maxSampleRad;
    ext->subsurfaceRadiusTexture              = (remixapi_TextureHandle)(uintptr_t)radTex;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocTranslucentExt(JNIEnv*, jclass,
    jlong transTex, jfloat ior,
    jfloat transR, jfloat transG, jfloat transB,
    jfloat measDist,
    jboolean hasThinWall, jfloat thinWall,
    jboolean useDiffuse,
    jlong chainNext)
{
    auto* ext = new remixapi_MaterialInfoTranslucentEXT{};
    ext->sType                          = REMIXAPI_STRUCT_TYPE_MATERIAL_INFO_TRANSLUCENT_EXT;
    ext->pNext                          = (void*)(uintptr_t)chainNext;
    ext->transmittanceTexture           = (remixapi_TextureHandle)(uintptr_t)transTex;
    ext->refractiveIndex                = ior;
    ext->transmittanceColor             = { transR, transG, transB };
    ext->transmittanceMeasurementDistance = measDist;
    ext->thinWallThickness_hasvalue     = hasThinWall ? 1u : 0u;
    ext->thinWallThickness_value        = thinWall;
    ext->useDiffuseLayer                = useDiffuse ? 1u : 0u;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocBlendExt(JNIEnv*, jclass,
    jboolean alphaTestEnabled, jint alphaTestRef, jint alphaTestCompareOp,
    jboolean alphaBlendEnabled,
    jint srcColor, jint dstColor, jint colorOp,
    jint tcArg1, jint tcArg2, jint tcOp,
    jint taArg1, jint taArg2, jint taOp,
    jint tFactor, jboolean isTexFactor,
    jint srcAlpha, jint dstAlpha, jint alphaOp,
    jint writeMask, jboolean isVertexBaked,
    jlong chainNext)
{
    auto* ext = new remixapi_InstanceInfoBlendEXT{};
    ext->sType                       = REMIXAPI_STRUCT_TYPE_INSTANCE_INFO_BLEND_EXT;
    ext->pNext                       = (void*)(uintptr_t)chainNext;
    ext->alphaTestEnabled            = alphaTestEnabled ? 1u : 0u;
    ext->alphaTestReferenceValue     = (uint8_t)alphaTestRef;
    ext->alphaTestCompareOp          = (uint32_t)alphaTestCompareOp;
    ext->alphaBlendEnabled           = alphaBlendEnabled ? 1u : 0u;
    ext->srcColorBlendFactor         = (uint32_t)srcColor;
    ext->dstColorBlendFactor         = (uint32_t)dstColor;
    ext->colorBlendOp                = (uint32_t)colorOp;
    ext->textureColorArg1Source      = (uint32_t)tcArg1;
    ext->textureColorArg2Source      = (uint32_t)tcArg2;
    ext->textureColorOperation       = (uint32_t)tcOp;
    ext->textureAlphaArg1Source      = (uint32_t)taArg1;
    ext->textureAlphaArg2Source      = (uint32_t)taArg2;
    ext->textureAlphaOperation       = (uint32_t)taOp;
    ext->tFactor                     = (uint32_t)tFactor;
    ext->isTextureFactorBlend        = isTexFactor ? 1u : 0u;
    ext->srcAlphaBlendFactor         = (uint32_t)srcAlpha;
    ext->dstAlphaBlendFactor         = (uint32_t)dstAlpha;
    ext->alphaBlendOp                = (uint32_t)alphaOp;
    ext->writeMask                   = (uint32_t)writeMask;
    ext->isVertexColorBakedLighting  = isVertexBaked ? 1u : 0u;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocBoneTransformsExt(JNIEnv* env, jclass,
    jobject transforms, jint count, jlong chainNext)
{
    auto* ext = new remixapi_InstanceInfoBoneTransformsEXT{};
    ext->sType                = REMIXAPI_STRUCT_TYPE_INSTANCE_INFO_BONE_TRANSFORMS_EXT;
    ext->pNext                = (void*)(uintptr_t)chainNext;
    ext->boneTransforms_count = (uint32_t)count;

    // 复制变换数据，便于立即复用 ByteBuffer。
    size_t bytes = (size_t)count * 48; // 每个变换包含 12 个浮点数，各占 4 字节。
    auto* copy = new uint8_t[bytes];
    memcpy(copy, env->GetDirectBufferAddress(transforms), bytes);
    ext->boneTransforms_values = (const remixapi_Transform*)copy;

    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocGpuInstancingExt(JNIEnv* env, jclass,
    jobject transforms, jint count, jlong chainNext)
{
    auto* ext = new remixapi_InstanceInfoGpuInstancingEXT{};
    ext->sType                    = REMIXAPI_STRUCT_TYPE_INSTANCE_INFO_GPU_INSTANCING_EXT;
    ext->pNext                    = (void*)(uintptr_t)chainNext;
    ext->instanceTransforms_count = (uint32_t)count;

    size_t bytes = (size_t)count * 48;
    auto* copy = new uint8_t[bytes];
    memcpy(copy, env->GetDirectBufferAddress(transforms), bytes);
    ext->instanceTransforms_values = (const remixapi_Transform*)copy;

    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocSphereExt(JNIEnv*, jclass,
    jfloat px, jfloat py, jfloat pz, jfloat radius,
    jboolean hasShaping,
    jfloat sdx, jfloat sdy, jfloat sdz,
    jfloat coneAngle, jfloat coneSoft, jfloat focusExp,
    jfloat volRadScale,
    jlong chainNext)
{
    auto* ext = new remixapi_LightInfoSphereEXT{};
    ext->sType                  = REMIXAPI_STRUCT_TYPE_LIGHT_INFO_SPHERE_EXT;
    ext->pNext                  = (void*)(uintptr_t)chainNext;
    ext->position               = { px, py, pz };
    ext->radius                 = radius;
    ext->shaping_hasvalue       = hasShaping ? 1u : 0u;
    ext->shaping_value.direction     = { sdx, sdy, sdz };
    ext->shaping_value.coneAngleDegrees = coneAngle;
    ext->shaping_value.coneSoftness  = coneSoft;
    ext->shaping_value.focusExponent = focusExp;
    ext->volumetricRadianceScale = volRadScale;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocDistantExt(JNIEnv*, jclass,
    jfloat dx, jfloat dy, jfloat dz,
    jfloat angDiam, jfloat volRadScale,
    jlong chainNext)
{
    auto* ext = new remixapi_LightInfoDistantEXT{};
    ext->sType                   = REMIXAPI_STRUCT_TYPE_LIGHT_INFO_DISTANT_EXT;
    ext->pNext                   = (void*)(uintptr_t)chainNext;
    ext->direction               = { dx, dy, dz };
    ext->angularDiameterDegrees  = angDiam;
    ext->volumetricRadianceScale = volRadScale;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocRectExt(JNIEnv*, jclass,
    jfloat px, jfloat py, jfloat pz,
    jfloat xax, jfloat xay, jfloat xaz, jfloat xSize,
    jfloat yax, jfloat yay, jfloat yaz, jfloat ySize,
    jfloat dx, jfloat dy, jfloat dz,
    jboolean hasShaping,
    jfloat sdx, jfloat sdy, jfloat sdz,
    jfloat coneAngle, jfloat coneSoft, jfloat focusExp,
    jfloat volRadScale,
    jlong chainNext)
{
    auto* ext = new remixapi_LightInfoRectEXT{};
    ext->sType              = REMIXAPI_STRUCT_TYPE_LIGHT_INFO_RECT_EXT;
    ext->pNext              = (void*)(uintptr_t)chainNext;
    ext->position           = { px, py, pz };
    ext->xAxis              = { xax, xay, xaz };
    ext->xSize              = xSize;
    ext->yAxis              = { yax, yay, yaz };
    ext->ySize              = ySize;
    ext->direction          = { dx, dy, dz };
    ext->shaping_hasvalue   = hasShaping ? 1u : 0u;
    ext->shaping_value.direction     = { sdx, sdy, sdz };
    ext->shaping_value.coneAngleDegrees = coneAngle;
    ext->shaping_value.coneSoftness  = coneSoft;
    ext->shaping_value.focusExponent = focusExp;
    ext->volumetricRadianceScale = volRadScale;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocDiskExt(JNIEnv*, jclass,
    jfloat px, jfloat py, jfloat pz,
    jfloat xax, jfloat xay, jfloat xaz, jfloat xRadius,
    jfloat yax, jfloat yay, jfloat yaz, jfloat yRadius,
    jfloat dx, jfloat dy, jfloat dz,
    jboolean hasShaping,
    jfloat sdx, jfloat sdy, jfloat sdz,
    jfloat coneAngle, jfloat coneSoft, jfloat focusExp,
    jfloat volRadScale,
    jlong chainNext)
{
    auto* ext = new remixapi_LightInfoDiskEXT{};
    ext->sType              = REMIXAPI_STRUCT_TYPE_LIGHT_INFO_DISK_EXT;
    ext->pNext              = (void*)(uintptr_t)chainNext;
    ext->position           = { px, py, pz };
    ext->xAxis              = { xax, xay, xaz };
    ext->xRadius            = xRadius;
    ext->yAxis              = { yax, yay, yaz };
    ext->yRadius            = yRadius;
    ext->direction          = { dx, dy, dz };
    ext->shaping_hasvalue   = hasShaping ? 1u : 0u;
    ext->shaping_value.direction     = { sdx, sdy, sdz };
    ext->shaping_value.coneAngleDegrees = coneAngle;
    ext->shaping_value.coneSoftness  = coneSoft;
    ext->shaping_value.focusExponent = focusExp;
    ext->volumetricRadianceScale = volRadScale;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocCylinderExt(JNIEnv*, jclass,
    jfloat px, jfloat py, jfloat pz,
    jfloat radius,
    jfloat ax, jfloat ay, jfloat az,
    jfloat axisLength,
    jfloat volRadScale,
    jlong chainNext)
{
    auto* ext = new remixapi_LightInfoCylinderEXT{};
    ext->sType                   = REMIXAPI_STRUCT_TYPE_LIGHT_INFO_CYLINDER_EXT;
    ext->pNext                   = (void*)(uintptr_t)chainNext;
    ext->position                = { px, py, pz };
    ext->radius                  = radius;
    ext->axis                    = { ax, ay, az };
    ext->axisLength              = axisLength;
    ext->volumetricRadianceScale = volRadScale;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocDomeExt(JNIEnv* env, jclass,
    jfloatArray jTransform, jlong colorTex, jfloat opacity, jint blendType,
    jlong chainNext)
{
    auto* ext = new remixapi_LightInfoDomeEXT{};
    ext->sType        = REMIXAPI_STRUCT_TYPE_LIGHT_INFO_DOME_EXT;
    ext->pNext        = (void*)(uintptr_t)chainNext;
    ext->colorTexture = (remixapi_TextureHandle)(uintptr_t)colorTex;
    ext->opacity      = opacity;
    ext->blendType    = blendType;

    jfloat* t = (jfloat*)env->GetPrimitiveArrayCritical(jTransform, nullptr);
    memcpy(&ext->transform, t, 12 * sizeof(float));
    env->ReleasePrimitiveArrayCritical(jTransform, t, JNI_ABORT);

    return (jlong)(uintptr_t)ext;
}

JNIEXPORT jlong JNICALL
Java_com_nvidia_rtxremix_RemixBridge_allocCameraParamExt(JNIEnv*, jclass,
    jfloat px, jfloat py, jfloat pz,
    jfloat fx, jfloat fy, jfloat fz,
    jfloat ux, jfloat uy, jfloat uz,
    jfloat rx, jfloat ry, jfloat rz,
    jfloat fovY, jfloat aspect, jfloat nearP, jfloat farP,
    jlong chainNext)
{
    auto* ext = new remixapi_CameraInfoParameterizedEXT{};
    ext->sType          = REMIXAPI_STRUCT_TYPE_CAMERA_INFO_PARAMETERIZED_EXT;
    ext->pNext          = (void*)(uintptr_t)chainNext;
    ext->position       = { px, py, pz };
    ext->forward        = { fx, fy, fz };
    ext->up             = { ux, uy, uz };
    ext->right          = { rx, ry, rz };
    ext->fovYInDegrees  = fovY;
    ext->aspect         = aspect;
    ext->nearPlane      = nearP;
    ext->farPlane       = farP;
    return (jlong)(uintptr_t)ext;
}

JNIEXPORT void JNICALL
Java_com_nvidia_rtxremix_RemixBridge_freeGpuInstancingHead(JNIEnv*, jclass, jlong extPtr)
{
    // pNext 是调用方借出的链。仅回收本次绘制分配的节点及其数组。
    auto* gpu = (remixapi_InstanceInfoGpuInstancingEXT*)(uintptr_t)extPtr;
    if (!gpu) return;
    delete[] (const uint8_t*)gpu->instanceTransforms_values;
    delete gpu;
}

JNIEXPORT void JNICALL
Java_com_nvidia_rtxremix_RemixBridge_freeExt(JNIEnv*, jclass, jlong extPtr)
{
    struct ExtHeader {
        uint32_t sType;
        void* pNext;
    };

    void* current = (void*)(uintptr_t)extPtr;
    while (current != nullptr) {
        auto* header = (ExtHeader*)current;
        uint32_t sType = header->sType;
        void* next = header->pNext;

        // 骨骼和 GPU 实例化扩展还需释放复制的变换数组。
        if (sType == REMIXAPI_STRUCT_TYPE_INSTANCE_INFO_BONE_TRANSFORMS_EXT) {
            auto* bone = (remixapi_InstanceInfoBoneTransformsEXT*)current;
            delete[] (uint8_t*)bone->boneTransforms_values;
        } else if (sType == REMIXAPI_STRUCT_TYPE_INSTANCE_INFO_GPU_INSTANCING_EXT) {
            auto* gpu = (remixapi_InstanceInfoGpuInstancingEXT*)current;
            delete[] (uint8_t*)gpu->instanceTransforms_values;
        }

        // 所有扩展结构都通过 operator new 分配，且都类似于普通数据类型（POD），
        // 因此无论实际类型是什么，都可以安全地在这里释放。
        operator delete(current);
        current = next;
    }
}

// ─── 可由 Java 调用的 Tracy 性能分析区域 ──────────────────────────────────

JNIEXPORT jlong JNICALL Java_com_nvidia_rtxremix_RemixBridge_tracyZoneBegin(
    JNIEnv* env, jclass, jstring name)
{
    std::lock_guard<std::mutex> lock(s_tracyMutex);
    if (!initTracyFunctionsLocked()) return 0;
    const char* cname = env->GetStringUTFChars(name, nullptr);
    if (!cname) return 0;
    const size_t nameLength = strlen(cname);
    uint64_t srcloc = remixCall([&] { return s_allocSrclocName(
        0, "Java", 4, cname, nameLength, cname, nameLength); });
    env->ReleaseStringUTFChars(name, cname);
    TracyCZoneCtx ctx = remixCall([&] { return s_emitZoneBeginAlloc(srcloc, 1); });
    return (jlong)ctx.id | ((jlong)ctx.active << 32);
}

JNIEXPORT void JNICALL Java_com_nvidia_rtxremix_RemixBridge_tracyZoneEnd(
    JNIEnv*, jclass, jlong packed)
{
    std::lock_guard<std::mutex> lock(s_tracyMutex);
    if (!packed || !s_emitZoneEnd) return;
    TracyCZoneCtx ctx;
    ctx.id     = (uint32_t)(packed & 0xFFFFFFFF);
    ctx.active = (int32_t)(packed >> 32);
    remixCall([&] { s_emitZoneEnd(ctx); });
}

JNIEXPORT void JNICALL Java_com_nvidia_rtxremix_RemixBridge_tracySetThreadName(
    JNIEnv* env, jclass, jstring name)
{
    std::lock_guard<std::mutex> lock(s_tracyMutex);
    if (!initTracyFunctionsLocked() || !s_setThreadName) return;
    const char* cname = env->GetStringUTFChars(name, nullptr);
    if (!cname) return;
    remixCall([&] { s_setThreadName(cname); });
    env->ReleaseStringUTFChars(name, cname);
}

// Tracy 用名称的地址标识绘图，并延迟读取字符，
// 因此交给 ___tracy_emit_plot 的指针须在整个进程生命周期内保持有效。
// 每个名称在此仅驻留一次，集合节点始终不会移动。
static std::set<std::string> s_plotNames;

static const char* internPlotName(JNIEnv* env, jstring name)
{
    const char* utf8 = env->GetStringUTFChars(name, nullptr);
    if (!utf8) return nullptr;
    const char* stable = s_plotNames.emplace(utf8).first->c_str();
    env->ReleaseStringUTFChars(name, utf8);
    return stable;
}

JNIEXPORT void JNICALL Java_com_nvidia_rtxremix_RemixBridge_tracyPlot(
    JNIEnv* env, jclass, jstring name, jdouble value)
{
    std::lock_guard<std::mutex> lock(s_tracyMutex);
    if (!initTracyFunctionsLocked() || !s_emitPlot) return;
    const char* stable = internPlotName(env, name);
    if (stable) remixCall([&] { s_emitPlot(stable, (double)value); });
}

JNIEXPORT void JNICALL Java_com_nvidia_rtxremix_RemixBridge_tracyMessage(
    JNIEnv* env, jclass, jstring message)
{
    std::lock_guard<std::mutex> lock(s_tracyMutex);
    if (!initTracyFunctionsLocked() || !s_emitMessage) return;
    const char* cmessage = env->GetStringUTFChars(message, nullptr);
    if (!cmessage) return;
    const size_t messageLength = strlen(cmessage);
    remixCall([&] { s_emitMessage(cmessage, messageLength, 0); });
    env->ReleaseStringUTFChars(message, cmessage);
}

JNIEXPORT void JNICALL Java_com_nvidia_rtxremix_RemixBridge_tracyFrameMark(
    JNIEnv* env, jclass, jstring name)
{
    std::lock_guard<std::mutex> lock(s_tracyMutex);
    if (!initTracyFunctionsLocked() || !s_emitFrameMark) return;
    const char* cname = nullptr;
    if (name) {
        cname = env->GetStringUTFChars(name, nullptr);
    }
    remixCall([&] { s_emitFrameMark(cname); });
    if (name) {
        env->ReleaseStringUTFChars(name, cname);
    }
}

typedef uint64_t GLuint64;
typedef void (*PFNGLCREATESEMAPHORESNVPROC)(GLsizei n, GLuint* semaphores);
typedef void (*PFNGLSEMAPHOREPARAMETERIVNVPROC)(GLuint semaphore, GLenum pname, const GLint* params);
typedef void (*PFNGLSEMAPHOREPARAMETERUI64VEXTPROC)(GLuint semaphore, GLenum pname, const GLuint64* params);

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_openglSemaphoreParameterui64vEXT(JNIEnv* env, jclass, jint semaphore, jint pname, jlong param0)
{
    if (!g_inited) return -1;

    static PFNGLSEMAPHOREPARAMETERUI64VEXTPROC glSemaphoreParameterui64vEXT = nullptr;
    if (!glSemaphoreParameterui64vEXT) {
      glSemaphoreParameterui64vEXT = (PFNGLSEMAPHOREPARAMETERUI64VEXTPROC)wglGetProcAddress("glSemaphoreParameterui64vEXT");
      if (!glSemaphoreParameterui64vEXT) {
        return -2; // 未找到。
      };
    }

    glSemaphoreParameterui64vEXT((GLuint)semaphore, (GLenum)pname,
                                 (const GLuint64 *)&param0);

    return 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_openglSemaphoreParameterivNV(JNIEnv* env, jclass, jint semaphore, jint pname, jint param0){
    if (!g_inited) return -1;

    static PFNGLSEMAPHOREPARAMETERIVNVPROC glSemaphoreParameterivNV = nullptr;
    if (!glSemaphoreParameterivNV) {
      glSemaphoreParameterivNV = (PFNGLSEMAPHOREPARAMETERIVNVPROC)wglGetProcAddress("glSemaphoreParameterivNV");
      if (!glSemaphoreParameterivNV) {
        return -2; // 未找到。
      };
    }

    glSemaphoreParameterivNV((GLuint)semaphore, (GLenum)pname,
                             (const GLint *)&param0);
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_nvidia_rtxremix_RemixBridge_openglCreateSemaphoresNV(JNIEnv* env, jclass)
{
    if (!g_inited) return 0;

    static PFNGLCREATESEMAPHORESNVPROC glCreateSemaphoresNV = nullptr;
    if (!glCreateSemaphoresNV) {
      glCreateSemaphoresNV = (PFNGLCREATESEMAPHORESNVPROC)wglGetProcAddress("glCreateSemaphoresNV");
      if (!glCreateSemaphoresNV) {
        return 0; // 未找到。
      };
    }

    GLuint semaphore = 0;
    glCreateSemaphoresNV(1, &semaphore);
    return (jint)semaphore;
}

} // 结束 extern "C" 代码块。
