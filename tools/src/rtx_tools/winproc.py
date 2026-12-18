# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""按 PID 获取 Windows 进程句柄，跟踪及结束由其他程序启动的进程，并查询进程可能接收到的短路径。"""

from __future__ import annotations

import ctypes
import functools
import math
import os
import subprocess
import time
from pathlib import Path

SYNCHRONIZE = 0x00100000
PROCESS_TERMINATE = 0x0001
PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
WAIT_OBJECT_0 = 0x0
WAIT_TIMEOUT = 0x102
# 无法打开进程时采用的退出码，通常是进程已结束。
# 进程最后一个句柄关闭后，Windows 不再为该 PID 保存退出码。
UNKNOWN_EXIT_CODE = -1
# 限制单次等待的最长时间，确保 wait() 阻塞期间 Python 仍能收到 Ctrl+C。
WAIT_SLICE_MS = 200


@functools.cache
def _kernel32():
    # 首次使用时才加载，确保在任何平台上都能导入此模块。
    if os.name != "nt":
        raise OSError("PidProcess needs Windows")
    from ctypes import wintypes

    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    for name, result, arguments in [
        ("OpenProcess", wintypes.HANDLE, [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]),
        ("WaitForSingleObject", wintypes.DWORD, [wintypes.HANDLE, wintypes.DWORD]),
        ("GetExitCodeProcess", wintypes.BOOL, [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]),
        ("TerminateProcess", wintypes.BOOL, [wintypes.HANDLE, wintypes.UINT]),
        ("CloseHandle", wintypes.BOOL, [wintypes.HANDLE]),
        ("GetShortPathNameW", wintypes.DWORD, [wintypes.LPCWSTR, wintypes.LPWSTR, wintypes.DWORD]),
    ]:
        function = getattr(kernel32, name)
        function.restype = result
        function.argtypes = arguments
    return kernel32


def short_path(path: Path) -> Path | None:
    """返回现有路径的 8.3 短路径，不存在可用路径时返回 None。

    应用程序可能接收短路径而非长路径。若卷不支持 8.3 名称，原样返回路径。
    """
    if os.name != "nt":
        return None
    kernel32 = _kernel32()
    # 首次调用返回所需缓冲区大小，包含终止符。再次调用返回写入长度，不含终止符。
    size = kernel32.GetShortPathNameW(str(path), None, 0)
    if not size:
        return None
    buffer = ctypes.create_unicode_buffer(size)
    length = kernel32.GetShortPathNameW(str(path), buffer, size)
    return Path(buffer.value) if 0 < length < size else None


class PidProcess:
    """为按 PID 找到的进程提供 client.GameProcess 指定的 subprocess.Popen 接口子集。

    构造时打开句柄，保证跟踪期间 PID 不被复用。退出码与 Windows 上的 Popen 一样为无符号数。
    无法打开进程时报告 UNKNOWN_EXIT_CODE。
    """

    def __init__(self, pid: int) -> None:
        self._pid = pid
        self._returncode: int | None = None
        self._handle = _kernel32().OpenProcess(
            SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_TERMINATE, False, pid
        )
        if not self._handle:
            self._handle = None
            self._returncode = UNKNOWN_EXIT_CODE

    @property
    def pid(self) -> int:
        return self._pid

    def poll(self) -> int | None:
        return self._wait_ms(0)

    def wait(self, timeout: float | None = None) -> int:
        """返回退出码。若进程在 timeout 秒后仍未退出，则抛出 subprocess.TimeoutExpired。"""
        deadline = None if timeout is None else time.monotonic() + timeout
        while True:
            remaining_ms = WAIT_SLICE_MS if deadline is None else math.ceil((deadline - time.monotonic()) * 1000)
            code = self._wait_ms(max(0, min(WAIT_SLICE_MS, remaining_ms)))
            if code is not None:
                return code
            if deadline is not None and time.monotonic() >= deadline:
                raise subprocess.TimeoutExpired(f"process {self._pid}", timeout or 0.0)

    def terminate(self) -> None:
        """按 Windows 的 Popen.terminate 语义以退出码 1 结束进程，已退出的进程不做处理。"""
        if self.poll() is not None:
            return
        if not _kernel32().TerminateProcess(self._handle, 1):
            error = ctypes.get_last_error()
            if self.poll() is None:
                raise ctypes.WinError(error)

    def kill(self) -> None:
        """Windows 只支持一种终止进程的方式，因此调用 terminate()。"""
        self.terminate()

    def _wait_ms(self, milliseconds: int) -> int | None:
        if self._returncode is not None:
            return self._returncode
        kernel32 = _kernel32()
        result = kernel32.WaitForSingleObject(self._handle, milliseconds)
        if result == WAIT_TIMEOUT:
            return None
        if result != WAIT_OBJECT_0:
            raise ctypes.WinError(ctypes.get_last_error())
        code = ctypes.c_ulong()
        if not kernel32.GetExitCodeProcess(self._handle, ctypes.byref(code)):
            raise ctypes.WinError(ctypes.get_last_error())
        self._returncode = code.value
        self._close()
        return self._returncode

    def _close(self) -> None:
        handle = getattr(self, "_handle", None)
        if handle is not None:
            self._handle = None
            _kernel32().CloseHandle(handle)

    def __del__(self) -> None:
        self._close()
