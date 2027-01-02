# Slows a running TV emulator's processor down to a box's speed (scripts/tv-emulator/README.md). Every
# few milliseconds its virtual cores run for a share of the time ([Run], 0-1) and are paused for the
# rest, so it is evenly slower, as a slower chip is. Only the virtual cores: they're the [Cores] threads
# that have used the most processor time (qemu doesn't name them). Its graphics threads run free:
# pausing them too made the screen far less smooth than a box's (Nov 1), since the emulator's own way
# of drawing is already slower than a box's graphics chip. It also keeps the emulator to [Cores] cores,
# one thread per physical core, as a box has.
#   powershell -File throttle.ps1 -Avd onn_tv -Run 0.4 [-PeriodMs 4] [-Cores 4]   (runs until stopped)
#   powershell -File throttle.ps1 -Avd onn_tv -Stop
# Windows' own CPU cap for a process was tried first (Nov 1): it counts over about a second, so short
# bursts (a 16 ms frame, a 100 ms test) ran at full speed and then stalled.
# The loop stops, and the emulator runs free again, when -Stop is given or the emulator closes.
param(
    [Parameter(Mandatory = $true)][string]$Avd,
    [double]$Run = 1.0,
    [double]$PeriodMs = 4,
    [int]$Cores = 4,
    [switch]$Stop
)
$ErrorActionPreference = 'Stop'
$flag = Join-Path $env:TEMP "tv-emulator-$Avd.throttle"

if ($Stop) {
    if (Test-Path $flag) { Set-Content $flag 'stop' }
    "asked the $Avd throttle to stop"
    return
}

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
public static class DutyCycle {
    [DllImport("kernel32.dll", SetLastError = true)] static extern IntPtr OpenThread(uint access, bool inherit, uint id);
    [DllImport("kernel32.dll")] static extern uint SuspendThread(IntPtr t);
    [DllImport("kernel32.dll")] static extern int ResumeThread(IntPtr t);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    static extern IntPtr CreateWaitableTimerExW(IntPtr attrs, string name, uint flags, uint access);
    [DllImport("kernel32.dll")]
    static extern bool SetWaitableTimer(IntPtr t, ref long due, int period, IntPtr f, IntPtr a, bool resume);
    [DllImport("kernel32.dll")] static extern uint WaitForSingleObject(IntPtr h, uint ms);
    const uint SuspendResume = 0x0002, HighResolution = 0x2, AllAccess = 0x1F0003;

    static IntPtr timer;
    static void Wait(double ms) {
        long due = -(long)(ms * 10000); // relative, in 100 ns
        SetWaitableTimer(timer, ref due, 0, IntPtr.Zero, IntPtr.Zero, false);
        WaitForSingleObject(timer, 0xFFFFFFFF);
    }

    // Runs until the flag file says stop or the process ends; leaves every thread running.
    public static void Loop(int pid, double run, double periodMs, string flag, int cores) {
        timer = CreateWaitableTimerExW(IntPtr.Zero, null, HighResolution, AllAccess);
        if (timer == IntPtr.Zero) throw new Exception("no high-resolution timer (Windows 10 1803 or later needed)");
        Process p = Process.GetProcessById(pid);
        var handles = new Dictionary<int, IntPtr>();
        var watch = Stopwatch.StartNew();
        long lastRefresh = -1000;
        try {
            while (!p.HasExited) {
                if (watch.ElapsedMilliseconds - lastRefresh >= 1000) {
                    lastRefresh = watch.ElapsedMilliseconds;
                    if (File.Exists(flag) && File.ReadAllText(flag).Trim() == "stop") break;
                    p.Refresh();
                    var busiest = new List<ProcessThread>();
                    foreach (ProcessThread t in p.Threads) busiest.Add(t);
                    busiest.Sort((a, b) => b.TotalProcessorTime.CompareTo(a.TotalProcessorTime));
                    var want = new HashSet<int>();
                    for (int i = 0; i < Math.Min(cores, busiest.Count); i++) want.Add(busiest[i].Id);
                    foreach (int id in new List<int>(handles.Keys))
                        if (!want.Contains(id)) { CloseHandle(handles[id]); handles.Remove(id); } // running: the loop resumed it
                    foreach (int id in want)
                        if (!handles.ContainsKey(id)) {
                            IntPtr h = OpenThread(SuspendResume, false, (uint)id);
                            if (h != IntPtr.Zero) handles[id] = h;
                        }
                }
                Wait(periodMs * run);
                foreach (IntPtr h in handles.Values) SuspendThread(h);
                Wait(periodMs * (1 - run));
                foreach (IntPtr h in handles.Values) ResumeThread(h);
            }
        } finally {
            // Never leave the emulator frozen: resume until each thread's count is back to zero.
            foreach (IntPtr h in handles.Values) { while (ResumeThread(h) > 1) { } CloseHandle(h); }
        }
    }
}
'@

$qemu = Get-CimInstance Win32_Process -Filter "Name like 'qemu-system%'" |
    Where-Object { $_.CommandLine -match "\b$Avd\b" } | Select-Object -First 1
if (-not $qemu) { throw "No running emulator for $Avd" }
$p = Get-Process -Id $qemu.ProcessId
if ($Cores -gt 0) {
    $mask = 0
    for ($i = 0; $i -lt $Cores; $i++) { $mask = $mask -bor (1 -shl ($i * 2)) }
    $p.ProcessorAffinity = [IntPtr]$mask
}
if ($Run -ge 1) { "$Avd on $Cores cores, not slowed"; return }
Set-Content $flag 'run'
"slowing $Avd (pid $($qemu.ProcessId)): its cores run $([math]::Round($Run * 100))% of every $PeriodMs ms, on $Cores cores"
[DutyCycle]::Loop($qemu.ProcessId, $Run, $PeriodMs, $flag, $Cores)
Remove-Item $flag -ErrorAction SilentlyContinue
"$Avd runs free again"
