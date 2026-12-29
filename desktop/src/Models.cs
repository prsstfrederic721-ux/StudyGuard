using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using System.Web.Script.Serialization;

namespace StudyGuardPC
{
    public enum AppCategory
    {
        Study = 0,
        Entertainment = 1,
        Social = 2,
        Game = 3,
        Other = 4
    }

    public enum MascotMood
    {
        Normal = 0,
        Warn = 1,
        Strict = 2
    }

    public static class CategoryMeta
    {
        public static string Label(AppCategory c)
        {
            switch (c)
            {
                case AppCategory.Study: return "学习创作";
                case AppCategory.Entertainment: return "短视频娱乐";
                case AppCategory.Social: return "社交通讯";
                case AppCategory.Game: return "游戏";
                default: return "工具其他";
            }
        }

        public static string HexColor(AppCategory c)
        {
            switch (c)
            {
                case AppCategory.Study: return "#34D399";
                case AppCategory.Entertainment: return "#EF4444";
                case AppCategory.Social: return "#60A5FA";
                case AppCategory.Game: return "#F59E0B";
                default: return "#94A3B8";
            }
        }

        public static AppCategory ParseOrOther(string name)
        {
            AppCategory c;
            if (!string.IsNullOrEmpty(name) && Enum.TryParse(name, true, out c)) return c;
            return AppCategory.Other;
        }
    }

    public class RectBox
    {
        public int Left;
        public int Top;
        public int Right;
        public int Bottom;

        public RectBox() { }
        public RectBox(int l, int t, int r, int b)
        {
            Left = l; Top = t; Right = r; Bottom = b;
        }
        public int Width { get { return Math.Max(0, Right - Left); } }
        public int Height { get { return Math.Max(0, Bottom - Top); } }
    }

    public class VisibleWindowInfo
    {
        public IntPtr Handle;
        public int Pid;
        public string ProcessName;     // lowercase without .exe, e.g. "msedge"
        public string DisplayName;     // friendly name, e.g. "Edge 浏览器"
        public string AppKey;          // grouping key (browsers may split by Study/Entertainment)
        public string Title;
        public RectBox Bounds;
        public bool IsForeground;
        public double SelfVisibleRatio; // 0..1 uncovered fraction of this window
        public double ScreenShare;      // 0..1 fraction of monitor occupied
        public AppCategory Category;
        public bool IsQualifiedDesktopWindow;
    }

    public class AppDayStat
    {
        public string AppKey { get; set; }
        public string ProcessName { get; set; }
        public string DisplayName { get; set; }
        public string Category { get; set; }
        public long VisibleSeconds { get; set; }   // 摆在桌面上真实可见在用的总秒数
        public long FocusSeconds { get; set; }     // 鼠标键盘主焦点秒数
        public double AreaShareAccum { get; set; } // 用于算平均占屏比
        public int SampleHits { get; set; }
        public string LastTitle { get; set; }

        public AppDayStat()
        {
            AppKey = "";
            ProcessName = "";
            DisplayName = "";
            Category = AppCategory.Other.ToString();
            LastTitle = "";
        }
    }

    public class TimelineEntry
    {
        public string Time { get; set; }        // HH:mm:ss
        public string Kind { get; set; }        // SNAPSHOT / WARN / HANDWRITE / EVENT
        public string FocusApp { get; set; }
        public string VisibleSummary { get; set; }
        public int WindowCount { get; set; }

        public TimelineEntry()
        {
            Time = "";
            Kind = "SNAPSHOT";
            FocusApp = "";
            VisibleSummary = "";
        }
    }

    public class DayStoreData
    {
        public string DateKey { get; set; }             // yyyy-MM-dd
        public long ActiveWallSeconds { get; set; }     // 电脑实际亮屏在座总秒数（墙钟，不翻倍）
        public long IdleSeconds { get; set; }           // 离座/无操作秒数
        public long LateNightSeconds { get; set; }      // 熬夜时段（如 01:30–06:00）秒数
        public long MultiWindowSeconds { get; set; }    // 桌面同时摆着 >=2 个在用窗口的秒数
        public long LongestStretchSeconds { get; set; } // 最长连续未离座使用秒数
        public int SessionCount { get; set; }           // 今日回座/开机活跃段次
        public long[] HourlyCategorySec { get; set; }   // 长度 24 * 5 = 120（按小时和类别）
        public Dictionary<string, AppDayStat> Apps { get; set; }
        public List<TimelineEntry> Timeline { get; set; }

        public DayStoreData()
        {
            DateKey = DateTime.Now.ToString("yyyy-MM-dd");
            HourlyCategorySec = new long[24 * 5];
            Apps = new Dictionary<string, AppDayStat>(StringComparer.OrdinalIgnoreCase);
            Timeline = new List<TimelineEntry>();
        }

        public void EnsureValid()
        {
            if (HourlyCategorySec == null || HourlyCategorySec.Length != 120)
                HourlyCategorySec = new long[120];
            if (Apps == null)
                Apps = new Dictionary<string, AppDayStat>(StringComparer.OrdinalIgnoreCase);
            if (Timeline == null)
                Timeline = new List<TimelineEntry>();
        }
    }

    public class RollingSlice
    {
        public long StartUnixSec { get; set; }
        public long EndUnixSec { get; set; }
        public string AppName { get; set; }

        public RollingSlice() { AppName = ""; }
        public RollingSlice(long s, long e, string name)
        {
            StartUnixSec = s; EndUnixSec = e; AppName = name;
        }
    }

    public class PcSettings
    {
        public int SampleIntervalSec { get; set; }
        public int IdleThresholdSec { get; set; }
        public double MinVisibleRatio { get; set; }     // 窗口自身至少露出 25%
        public double MinScreenShare { get; set; }      // 窗口至少占屏幕面积 6%
        public bool SplitBrowserByContent { get; set; } // 浏览器按学习/娱乐/浏览自动细分

        // 30 分钟防卡空隙娱乐提醒
        public bool RollingGuardEnabled { get; set; }
        public int RollingWindowMinutes { get; set; }
        public int RollingEntertainmentLimitMinutes { get; set; }
        public bool QuietWhenRecordingOrMeeting { get; set; }

        // 悬浮 Q 版时洄设置
        public bool FloatingEnabled { get; set; }
        public int FloatingSizePx { get; set; }
        public double FloatingIdleOpacity { get; set; }
        public double FloatingLeft { get; set; }
        public double FloatingTop { get; set; }

        // 深夜熬夜线（默认 01:30）
        public int SleepTargetHour { get; set; }
        public int SleepTargetMinute { get; set; }

        // 自定义词库与分类覆盖
        public string StudyKeywords { get; set; }
        public string EntertainmentKeywords { get; set; }
        public List<string> IgnoredProcesses { get; set; }
        public Dictionary<string, string> CustomCategories { get; set; }
        public List<RollingSlice> SavedRollingSlices { get; set; }

        public PcSettings()
        {
            SampleIntervalSec = 5;
            IdleThresholdSec = 120;
            MinVisibleRatio = 0.25;
            MinScreenShare = 0.06;
            SplitBrowserByContent = true;

            RollingGuardEnabled = true;
            RollingWindowMinutes = 30;
            RollingEntertainmentLimitMinutes = 15;
            QuietWhenRecordingOrMeeting = true;

            FloatingEnabled = true;
            FloatingSizePx = 76;
            FloatingIdleOpacity = 0.78;
            FloatingLeft = -1;
            FloatingTop = -1;

            SleepTargetHour = 1;
            SleepTargetMinute = 30;

            StudyKeywords = "六级|四级|雅思|托福|单词|词汇|听力|阅读|真题|作文|语法|考研|保研|考试|期末|复习|计划|英语|英語|考試|複習|計劃|計畫|學習|單詞|詞彙|聽力|閱讀|論文|筆記|課件|文檔|知网|学术|论文|文献|创意星球|学院奖|大广赛|学习通|超星|教程|干货|文档|github|stackoverflow|python|kotlin|android|达芬奇|blender|3d打印|剪辑|摄影|编导|导演|笔记|自习|复盘";
            EntertainmentKeywords = "抖音|douyin|bilibili|哔哩哔哩|哔哩|快手|小红书|微博|知乎|爱奇艺|腾讯视频|优酷|柠檬剧场|netflix|youtube|虎牙|斗鱼|直播|番剧|短剧";
            IgnoredProcesses = new List<string>
            {
                "冬境豆包皮肤", "白龍娘夜航", "电脑学习监督",
                "searchhost", "startmenuexperiencehost", "shellexperiencehost",
                "textinputhost", "lockapp", "nvidia overlay", "rtss", "wallpaper32", "wallpaper64"
            };
            CustomCategories = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            SavedRollingSlices = new List<RollingSlice>();
        }
    }

    public class StorageManager
    {
        public string RootDir { get; private set; }
        public string DataDir { get; private set; }
        public string ExportDir { get; private set; }
        public string SettingsPath { get; private set; }

        private readonly JavaScriptSerializer _json;

        public StorageManager(string rootDir)
        {
            RootDir = rootDir;
            DataDir = Path.Combine(rootDir, "data");
            ExportDir = Path.Combine(rootDir, "exports");
            SettingsPath = Path.Combine(DataDir, "settings.json");
            Directory.CreateDirectory(DataDir);
            Directory.CreateDirectory(ExportDir);
            _json = new JavaScriptSerializer();
            _json.MaxJsonLength = 16 * 1024 * 1024;
        }

        public PcSettings LoadSettings()
        {
            try
            {
                if (File.Exists(SettingsPath))
                {
                    string raw = File.ReadAllText(SettingsPath, Encoding.UTF8);
                    PcSettings s = _json.Deserialize<PcSettings>(raw);
                    if (s != null)
                    {
                        if (s.IgnoredProcesses == null) s.IgnoredProcesses = new PcSettings().IgnoredProcesses;
                        if (s.CustomCategories == null) s.CustomCategories = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                        if (s.SavedRollingSlices == null) s.SavedRollingSlices = new List<RollingSlice>();
                        if (s.SampleIntervalSec < 2) s.SampleIntervalSec = 5;
                        if (s.IdleThresholdSec < 30) s.IdleThresholdSec = 120;
                        if (s.RollingWindowMinutes < 10) s.RollingWindowMinutes = 30;
                        if (s.RollingEntertainmentLimitMinutes < 1) s.RollingEntertainmentLimitMinutes = 15;
                        return s;
                    }
                }
            }
            catch { }
            return new PcSettings();
        }

        public void SaveSettings(PcSettings s)
        {
            try
            {
                string raw = _json.Serialize(s);
                string tmp = SettingsPath + ".tmp";
                File.WriteAllText(tmp, raw, new UTF8Encoding(false));
                if (File.Exists(SettingsPath)) File.Delete(SettingsPath);
                File.Move(tmp, SettingsPath);
            }
            catch { }
        }

        public DayStoreData LoadDay(string dateKey)
        {
            string p = Path.Combine(DataDir, "day_" + dateKey + ".json");
            try
            {
                if (File.Exists(p))
                {
                    string raw = File.ReadAllText(p, Encoding.UTF8);
                    DayStoreData d = _json.Deserialize<DayStoreData>(raw);
                    if (d != null)
                    {
                        d.DateKey = dateKey;
                        d.EnsureValid();
                        return d;
                    }
                }
            }
            catch { }
            DayStoreData fresh = new DayStoreData();
            fresh.DateKey = dateKey;
            return fresh;
        }

        public void SaveDay(DayStoreData d)
        {
            try
            {
                d.EnsureValid();
                string p = Path.Combine(DataDir, "day_" + d.DateKey + ".json");
                string tmp = p + ".tmp";
                File.WriteAllText(tmp, _json.Serialize(d), new UTF8Encoding(false));
                if (File.Exists(p)) File.Delete(p);
                File.Move(tmp, p);
            }
            catch { }
        }

        public void PruneOldDays(int keepDays)
        {
            try
            {
                DateTime cutoff = DateTime.Today.AddDays(-keepDays);
                string[] files = Directory.GetFiles(DataDir, "day_*.json");
                foreach (string f in files)
                {
                    string name = Path.GetFileNameWithoutExtension(f);
                    if (name.Length == 14 && name.StartsWith("day_"))
                    {
                        DateTime dt;
                        if (DateTime.TryParseExact(name.Substring(4), "yyyy-MM-dd", null,
                            System.Globalization.DateTimeStyles.None, out dt))
                        {
                            if (dt < cutoff) File.Delete(f);
                        }
                    }
                }
            }
            catch { }
        }
    }
}
