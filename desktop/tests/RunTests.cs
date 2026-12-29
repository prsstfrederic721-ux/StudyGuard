using System;
using System.Collections.Generic;
using System.IO;
using StudyGuardPC;

public static class RunTests
{
    private static int _passed = 0;

    private static void Assert(bool cond, string msg)
    {
        if (!cond) throw new Exception("ASSERT FAILED: " + msg);
        _passed++;
    }

    public static int Main()
    {
        TestSplitScreenAndOcclusion();
        TestDualMonitorHorizontalAndVertical();
        TestDualTrackAccountingNoDoubleWallClock();
        TestBrowserStudyVsEntertainmentClassification();
        TestRolling30MinAntiGapAlert();
        TestIdleAndRecordingQuiet();
        Console.WriteLine("ALL PC TESTS PASSED (" + _passed + " assertions)");
        return 0;
    }

    private static void TestSplitScreenAndOcclusion()
    {
        List<RectBox> monitors = new List<RectBox> { new RectBox(0, 0, 1920, 1080) };
        VisibleWindowInfo leftWord = new VisibleWindowInfo
        {
            ProcessName = "winword", AppKey = "winword", DisplayName = "Word",
            Bounds = new RectBox(0, 0, 960, 1080), IsForeground = true, Category = AppCategory.Study
        };
        VisibleWindowInfo rightEdge = new VisibleWindowInfo
        {
            ProcessName = "msedge", AppKey = "msedge#study", DisplayName = "Edge · 学习",
            Bounds = new RectBox(960, 0, 1920, 1080), IsForeground = false, Category = AppCategory.Study
        };
        // 完全被左右两个窗口盖住的后台窗口（Z 序排在最后）
        VisibleWindowInfo coveredSteam = new VisibleWindowInfo
        {
            ProcessName = "steam", AppKey = "steam", DisplayName = "Steam",
            Bounds = new RectBox(100, 100, 1800, 980), IsForeground = false, Category = AppCategory.Game
        };
        // 屏幕外隐藏窗（类似豆包旧版 (0, -1414)）
        VisibleWindowInfo offscreen = new VisibleWindowInfo
        {
            ProcessName = "doubao", AppKey = "doubao", DisplayName = "豆包",
            Bounds = new RectBox(0, -1414, 1320, -400), IsForeground = false, Category = AppCategory.Study
        };

        List<VisibleWindowInfo> wins = new List<VisibleWindowInfo> { leftWord, rightEdge, coveredSteam, offscreen };
        WindowScanner.ComputeOcclusion(monitors, wins, 0.25, 0.06);

        Assert(leftWord.IsQualifiedDesktopWindow && leftWord.ScreenShare > 0.45, "左半屏焦点 Word 应识别为在用");
        Assert(rightEdge.IsQualifiedDesktopWindow && rightEdge.ScreenShare > 0.45, "右半屏非焦点 Edge 应同步识别为桌面在用");
        Assert(!coveredSteam.IsQualifiedDesktopWindow && coveredSteam.SelfVisibleRatio < 0.01, "被完全挡住的 Steam 必须剔除");
        Assert(!offscreen.IsQualifiedDesktopWindow, "屏幕外隐藏窗必须剔除");
    }

    private static void TestDualMonitorHorizontalAndVertical()
    {
        // 模拟真实双屏：主屏 2560x1380 + 右侧竖屏 900x1540 (X=2560, Y=-392)
        List<RectBox> monitors = new List<RectBox>
        {
            new RectBox(0, 0, 2560, 1380),
            new RectBox(2560, -392, 3460, 1148)
        };
        VisibleWindowInfo mainCode = new VisibleWindowInfo
        {
            ProcessName = "code", AppKey = "code", DisplayName = "VS Code",
            Bounds = new RectBox(0, 0, 2560, 1380), IsForeground = true, Category = AppCategory.Study
        };
        VisibleWindowInfo sideDoubao = new VisibleWindowInfo
        {
            ProcessName = "doubao", AppKey = "doubao", DisplayName = "豆包",
            Bounds = new RectBox(2560, -392, 3460, 400), IsForeground = false, Category = AppCategory.Study
        };
        VisibleWindowInfo sideWechat = new VisibleWindowInfo
        {
            ProcessName = "weixin", AppKey = "weixin", DisplayName = "微信",
            Bounds = new RectBox(2560, 400, 3460, 1148), IsForeground = false, Category = AppCategory.Social
        };
        List<VisibleWindowInfo> wins = new List<VisibleWindowInfo> { mainCode, sideDoubao, sideWechat };
        WindowScanner.ComputeOcclusion(monitors, wins, 0.25, 0.06);

        Assert(mainCode.IsQualifiedDesktopWindow && mainCode.ScreenShare > 0.95, "主屏全屏 VS Code 应识别为在用");
        Assert(sideDoubao.IsQualifiedDesktopWindow && sideDoubao.ScreenShare > 0.45, "副屏上半部豆包应识别为同屏在用");
        Assert(sideWechat.IsQualifiedDesktopWindow && sideWechat.ScreenShare > 0.45, "副屏下半部微信应识别为同屏在用");
    }

    private static void TestDualTrackAccountingNoDoubleWallClock()
    {
        string tmpDir = @"G:\Antigravity\temp\sgpc_test_dual";
        if (Directory.Exists(tmpDir)) Directory.Delete(tmpDir, true);
        StorageManager storage = new StorageManager(tmpDir);
        PcSettings cfg = new PcSettings();
        UsageEngine engine = new UsageEngine(storage, cfg);

        DateTime baseT = new DateTime(2026, 12, 30, 10, 0, 0);
        // 连续 12 次采样（每次 5 秒 = 60 秒），桌面上同时摆着 Word(焦点) + Edge(副屏)
        for (int i = 0; i < 12; i++)
        {
            VisibleWindowInfo w1 = new VisibleWindowInfo
            {
                ProcessName = "winword", AppKey = "winword", DisplayName = "Word",
                Title = "论文.docx", IsForeground = true, ScreenShare = 0.5, SelfVisibleRatio = 1.0, Category = AppCategory.Study
            };
            VisibleWindowInfo w2 = new VisibleWindowInfo
            {
                ProcessName = "msedge", AppKey = "msedge#study", DisplayName = "Edge · 学习查资料",
                Title = "知网文献", IsForeground = false, ScreenShare = 0.5, SelfVisibleRatio = 1.0, Category = AppCategory.Study
            };
            DesktopScanResult scan = new DesktopScanResult
            {
                Timestamp = baseT.AddSeconds(i * 5),
                IdleSeconds = 1,
                IsLocked = false,
                ForegroundWindow = w1,
                DesktopActiveWindows = new List<VisibleWindowInfo> { w1, w2 }
            };
            engine.ProcessSample(scan, 5);
        }

        Assert(engine.Today.ActiveWallSeconds == 60, "电脑墙钟总时长必须严格为 60 秒，绝不翻倍");
        Assert(engine.Today.MultiWindowSeconds == 60, "同屏多窗时长应为 60 秒");
        Assert(engine.Today.Apps["winword"].VisibleSeconds == 60 && engine.Today.Apps["winword"].FocusSeconds == 60, "Word 桌面在用与焦点均应为 60 秒");
        Assert(engine.Today.Apps["msedge#study"].VisibleSeconds == 60 && engine.Today.Apps["msedge#study"].FocusSeconds == 0, "右侧同屏 Edge 桌面在用应为 60 秒、主焦点 0 秒");
        Directory.Delete(tmpDir, true);
    }

    private static void TestBrowserStudyVsEntertainmentClassification()
    {
        PcSettings cfg = new PcSettings();
        VisibleWindowInfo biliStudy = new VisibleWindowInfo { ProcessName = "chrome", Title = "2026六级英语听力精讲 - 哔哩哔哩 - Google Chrome" };
        VisibleWindowInfo biliFun = new VisibleWindowInfo { ProcessName = "chrome", Title = "搞笑猫猫合集 - 哔哩哔哩 - Google Chrome" };
        WindowScanner.ClassifyWindow(biliStudy, cfg);
        WindowScanner.ClassifyWindow(biliFun, cfg);

        Assert(biliStudy.Category == AppCategory.Study && biliStudy.AppKey == "chrome#study", "B站看六级学习视频必须豁免归为学习创作");
        Assert(biliFun.Category == AppCategory.Entertainment && biliFun.AppKey == "chrome#ent", "B站刷搞笑视频应归为短视频娱乐");
    }

    private static void TestRolling30MinAntiGapAlert()
    {
        string tmpDir = @"G:\Antigravity\temp\sgpc_test_roll";
        if (Directory.Exists(tmpDir)) Directory.Delete(tmpDir, true);
        StorageManager storage = new StorageManager(tmpDir);
        PcSettings cfg = new PcSettings();
        cfg.RollingWindowMinutes = 30;
        cfg.RollingEntertainmentLimitMinutes = 15;
        UsageEngine engine = new UsageEngine(storage, cfg);

        DateTime t = new DateTime(2026, 12, 30, 14, 0, 0);
        VisibleWindowInfo dy = new VisibleWindowInfo
        {
            ProcessName = "chrome", AppKey = "chrome#ent", DisplayName = "Chrome · 视频娱乐",
            Title = "抖音网页版", IsForeground = true, ScreenShare = 0.8, SelfVisibleRatio = 1.0, Category = AppCategory.Entertainment
        };

        // 第 1 段：刷 8 分钟（96 × 5s）
        for (int i = 0; i < 96; i++)
        {
            t = t.AddSeconds(5);
            engine.ProcessSample(new DesktopScanResult { Timestamp = t, IdleSeconds = 0, ForegroundWindow = dy, DesktopActiveWindows = new List<VisibleWindowInfo> { dy } }, 5);
        }
        // 中途卡 6 分钟空隙去切到 Word
        VisibleWindowInfo word = new VisibleWindowInfo
        {
            ProcessName = "winword", AppKey = "winword", DisplayName = "Word",
            Title = "稿子.docx", IsForeground = true, ScreenShare = 1.0, SelfVisibleRatio = 1.0, Category = AppCategory.Study
        };
        t = t.AddMinutes(6);
        engine.ProcessSample(new DesktopScanResult { Timestamp = t, IdleSeconds = 0, ForegroundWindow = word, DesktopActiveWindows = new List<VisibleWindowInfo> { word } }, 5);

        // 第 2 段：再刷 7 分钟 → 30 分钟内累计满 15 分钟触发提醒！
        GuardAlertEvent fired = null;
        for (int i = 0; i < 84; i++)
        {
            t = t.AddSeconds(5);
            GuardAlertEvent ev = engine.ProcessSample(new DesktopScanResult { Timestamp = t, IdleSeconds = 0, ForegroundWindow = dy, DesktopActiveWindows = new List<VisibleWindowInfo> { dy } }, 5);
            if (ev != null) fired = ev;
        }
        Assert(fired != null && engine.CurrentMood == MascotMood.Strict, "PC 端 30 分钟累计满 15 分钟娱乐应触发防卡空隙提醒与超标表情");
        Directory.Delete(tmpDir, true);
    }

    private static void TestIdleAndRecordingQuiet()
    {
        string tmpDir = @"G:\Antigravity\temp\sgpc_test_idle";
        if (Directory.Exists(tmpDir)) Directory.Delete(tmpDir, true);
        StorageManager storage = new StorageManager(tmpDir);
        PcSettings cfg = new PcSettings();
        UsageEngine engine = new UsageEngine(storage, cfg);

        DateTime t = new DateTime(2026, 12, 30, 16, 0, 0);
        DesktopScanResult idleScan = new DesktopScanResult { Timestamp = t, IdleSeconds = 180, IsLocked = false };
        engine.ProcessSample(idleScan, 5);
        Assert(engine.Today.ActiveWallSeconds == 0 && engine.Today.IdleSeconds == 5, "无操作超 120 秒应计为离座而不虚增活跃时长");
        Directory.Delete(tmpDir, true);
    }
}
