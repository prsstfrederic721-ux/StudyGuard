using System;
using System.Collections.Generic;
using System.IO;
using System.Text;

namespace StudyGuardPC
{
    public class PortraitSummary
    {
        public string DateKey;
        public long ActiveWallSeconds;
        public long IdleSeconds;
        public long LateNightSeconds;
        public long MultiWindowSeconds;
        public long LongestStretchSeconds;
        public int SessionCount;
        public long StudySeconds;
        public long EntertainmentSeconds;
        public long SocialSeconds;
        public long GameSeconds;
        public long OtherSeconds;
        public int PeakHour;
        public int PeakEntertainmentHour;
        public List<string> Tags;
        public string SummaryText;

        public PortraitSummary()
        {
            DateKey = "";
            PeakHour = -1;
            PeakEntertainmentHour = -1;
            Tags = new List<string>();
            SummaryText = "";
        }
    }

    public class GuardAlertEvent
    {
        public string Title;
        public string Message;
        public MascotMood Mood;
    }

    /// <summary>
    /// 双轨电脑使用计时器 + 30 分钟娱乐防卡空隙状态机 + 24 小时时间画像分析。
    ///
    /// 核心设计：
    /// - 墙钟总时长 (ActiveWallSeconds)：同一时间无论开几个窗口，每秒只记 1 秒（真实电脑开屏在座时长）。
    /// - 桌面在用时长 (VisibleSeconds)：只要窗口摆在桌面上真实露出，每个在用软件都记完整时间，
    ///   完美还原 PC 多窗口分屏办公/学习实况！
    /// - 主焦点时长 (FocusSeconds)：只记当前鼠标键盘所在窗口，各项之和严格等于墙钟总时长。
    /// </summary>
    public class UsageEngine
    {
        private const string SharedHandwriteFlagPath = @"F:\智能体工作档案\监督程序\数据\手写学习.flag";

        public PcSettings Settings { get; private set; }
        public StorageManager Storage { get; private set; }
        public DayStoreData Today { get; private set; }
        public DesktopScanResult LastScan { get; private set; }
        public MascotMood CurrentMood { get; private set; }
        public string LiveStatusLine { get; private set; }

        private readonly List<RollingSlice> _rollingEntSlices = new List<RollingSlice>();
        private long _currentStretchSec;
        private bool _wasActiveLastTick;
        private DateTime _lastSaveTime = DateTime.Now;
        private DateTime _lastTimelineSnap = DateTime.MinValue;
        private DateTime _lastAlertTime = DateTime.MinValue;

        public UsageEngine(StorageManager storage, PcSettings settings)
        {
            Storage = storage;
            Settings = settings;
            Today = storage.LoadDay(DateTime.Now.ToString("yyyy-MM-dd"));
            if (settings.SavedRollingSlices != null)
            {
                _rollingEntSlices.AddRange(settings.SavedRollingSlices);
                PruneRolling(ToUnixSec(DateTime.Now));
            }
            CurrentMood = MascotMood.Normal;
            LiveStatusLine = "时洄守护就绪";
            storage.PruneOldDays(60);
        }

        public void ApplySettings(PcSettings newSettings)
        {
            Settings = newSettings;
            Settings.SavedRollingSlices = new List<RollingSlice>(_rollingEntSlices);
            Storage.SaveSettings(Settings);
        }

        public bool IsHandwriteModeActive(DateTime now)
        {
            try
            {
                if (File.Exists(SharedHandwriteFlagPath))
                {
                    string raw = File.ReadAllText(SharedHandwriteFlagPath, Encoding.UTF8).Trim();
                    DateTime dl;
                    if (DateTime.TryParseExact(raw, "yyyy-MM-dd HH:mm:ss", null,
                        System.Globalization.DateTimeStyles.None, out dl))
                    {
                        return now <= dl;
                    }
                }
            }
            catch { }
            return false;
        }

        public void SetHandwriteMode(int minutes)
        {
            try
            {
                string dir = Path.GetDirectoryName(SharedHandwriteFlagPath);
                if (!string.IsNullOrEmpty(dir) && Directory.Exists(dir))
                {
                    if (minutes <= 0)
                    {
                        if (File.Exists(SharedHandwriteFlagPath)) File.Delete(SharedHandwriteFlagPath);
                    }
                    else
                    {
                        string dl = DateTime.Now.AddMinutes(minutes).ToString("yyyy-MM-dd HH:mm:ss");
                        File.WriteAllText(SharedHandwriteFlagPath, dl, new UTF8Encoding(false));
                    }
                }
            }
            catch { }
        }

        /// <summary>
        /// 处理一次桌面扫描采样（纯逻辑，可直接传入模拟扫描结果做单元测试）。
        /// </summary>
        public GuardAlertEvent ProcessSample(DesktopScanResult scan, int deltaSec)
        {
            if (scan == null) return null;
            LastScan = scan;
            if (deltaSec <= 0)
            {
                LiveStatusLine = BuildLiveStatus(scan, GetRollingEntertainmentSeconds(ToUnixSec(scan.Timestamp)), IsHandwriteModeActive(scan.Timestamp));
                return null;
            }
            DateTime now = scan.Timestamp;

            // 跨午夜自动切日
            string dayKey = now.ToString("yyyy-MM-dd");
            if (!string.Equals(dayKey, Today.DateKey, StringComparison.Ordinal))
            {
                FlushToDisk();
                Today = Storage.LoadDay(dayKey);
                _currentStretchSec = 0;
                _wasActiveLastTick = false;
            }

            long unixNow = ToUnixSec(now);
            PruneRolling(unixNow);

            bool handwrite = IsHandwriteModeActive(now);
            bool isIdleOrLocked = scan.IsLocked || (!handwrite && scan.IdleSeconds >= Settings.IdleThresholdSec);

            if (isIdleOrLocked)
            {
                Today.IdleSeconds += deltaSec;
                _currentStretchSec = 0;
                _wasActiveLastTick = false;
                CurrentMood = MascotMood.Normal;
                LiveStatusLine = scan.IsLocked ? "已锁屏 · 暂停计时" : "离座空闲 · 暂停计时";
                MaybePeriodicSave(now);
                return null;
            }

            // 活跃使用段计数
            if (!_wasActiveLastTick)
            {
                Today.SessionCount++;
                _wasActiveLastTick = true;
            }
            _currentStretchSec += deltaSec;
            if (_currentStretchSec > Today.LongestStretchSeconds)
                Today.LongestStretchSeconds = _currentStretchSec;

            // 1. 墙钟活跃总时长（每秒只记 1 秒，不因多窗口翻倍）
            Today.ActiveWallSeconds += deltaSec;
            if (scan.DesktopActiveWindows.Count >= 2)
                Today.MultiWindowSeconds += deltaSec;

            // 熬夜时段（例如 01:30–06:00）
            int minOfDay = now.Hour * 60 + now.Minute;
            int sleepLine = Settings.SleepTargetHour * 60 + Settings.SleepTargetMinute;
            if (minOfDay >= sleepLine && minOfDay < 360)
                Today.LateNightSeconds += deltaSec;

            // 2. 双轨记录每个桌面可见窗口（桌面在用时长 + 主焦点时长）
            bool hasStudyVisible = handwrite;
            bool hasEntVisible = false;
            string entLabel = "";

            if (handwrite)
            {
                AddOrUpdateApp("handwrite_study", "handwrite", "手写/离线学习", AppCategory.Study, deltaSec, true, 1.0, "[手写模式]");
            }

            AppCategory dominantCat = handwrite ? AppCategory.Study : AppCategory.Other;
            if (!handwrite && scan.ForegroundWindow != null)
                dominantCat = scan.ForegroundWindow.Category;

            for (int i = 0; i < scan.DesktopActiveWindows.Count; i++)
            {
                VisibleWindowInfo w = scan.DesktopActiveWindows[i];
                AddOrUpdateApp(w.AppKey, w.ProcessName, w.DisplayName, w.Category, deltaSec, w.IsForeground, w.ScreenShare, w.Title);

                if (w.Category == AppCategory.Study) hasStudyVisible = true;
                if (w.Category == AppCategory.Entertainment || w.Category == AppCategory.Game)
                {
                    hasEntVisible = true;
                    if (string.IsNullOrEmpty(entLabel)) entLabel = w.DisplayName;
                }
            }

            // 小时时间画像（按墙钟总时长归入主焦点类别；若焦点是其他但桌面上摆着学习软件则优先归学习）
            if (!handwrite && dominantCat == AppCategory.Other)
            {
                if (hasStudyVisible) dominantCat = AppCategory.Study;
                else if (hasEntVisible) dominantCat = AppCategory.Entertainment;
            }
            int hIdx = now.Hour * 5 + (int)dominantCat;
            if (hIdx >= 0 && hIdx < Today.HourlyCategorySec.Length)
                Today.HourlyCategorySec[hIdx] += deltaSec;

            // 3. 30 分钟滑动窗口娱乐监测（仅在纯娱乐/游戏占屏且非手写学习时计入）
            GuardAlertEvent alert = null;
            bool countAsEntertainment = !handwrite && hasEntVisible &&
                (scan.ForegroundWindow != null &&
                 (scan.ForegroundWindow.Category == AppCategory.Entertainment || scan.ForegroundWindow.Category == AppCategory.Game));

            if (countAsEntertainment)
            {
                AppendRollingSlice(unixNow - deltaSec, unixNow, entLabel);
            }

            long rollSec = GetRollingEntertainmentSeconds(unixNow);
            long limitSec = Settings.RollingEntertainmentLimitMinutes * 60L;

            if (Settings.RollingGuardEnabled && countAsEntertainment && rollSec >= limitSec)
            {
                CurrentMood = MascotMood.Strict;
                bool canNotify = !Settings.QuietWhenRecordingOrMeeting || !scan.IsRecordingOrMeeting;
                if (canNotify && (now - _lastAlertTime).TotalMinutes >= 10.0)
                {
                    _lastAlertTime = now;
                    alert = new GuardAlertEvent();
                    alert.Title = "半小时娱乐已达上限 · 时洄提醒";
                    alert.Message = string.Format("近 {0} 分钟内桌面娱乐/游戏已累计 {1}（上限 {2} 分钟）。先收一收，切回正事吧。",
                        Settings.RollingWindowMinutes, FormatDurationShort(rollSec), Settings.RollingEntertainmentLimitMinutes);
                    alert.Mood = MascotMood.Strict;
                    AppendTimeline(now, "WARN", entLabel, alert.Message, scan.DesktopActiveWindows.Count);
                }
            }
            else if (Settings.RollingGuardEnabled && countAsEntertainment && rollSec >= (limitSec * 2L / 3L))
            {
                CurrentMood = MascotMood.Warn;
            }
            else
            {
                CurrentMood = MascotMood.Normal;
            }

            // 4. 定期写入轻量时间线快照（每 5 分钟一条，不撑爆 JSON）
            if ((now - _lastTimelineSnap).TotalMinutes >= 5.0)
            {
                _lastTimelineSnap = now;
                string fg = scan.ForegroundWindow != null ? scan.ForegroundWindow.DisplayName : (handwrite ? "手写学习" : "桌面");
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < Math.Min(4, scan.DesktopActiveWindows.Count); i++)
                {
                    if (i > 0) sb.Append(" + ");
                    VisibleWindowInfo w = scan.DesktopActiveWindows[i];
                    sb.Append(w.DisplayName).Append(string.Format("({0:0}%)", w.ScreenShare * 100.0));
                }
                AppendTimeline(now, handwrite ? "HANDWRITE" : "SNAPSHOT", fg, sb.ToString(), scan.DesktopActiveWindows.Count);
            }

            LiveStatusLine = BuildLiveStatus(scan, rollSec, handwrite);
            MaybePeriodicSave(now);
            return alert;
        }

        private void AddOrUpdateApp(string key, string proc, string disp, AppCategory cat, int deltaSec, bool isFocus, double share, string title)
        {
            AppDayStat st;
            if (!Today.Apps.TryGetValue(key, out st))
            {
                st = new AppDayStat();
                st.AppKey = key;
                st.ProcessName = proc;
                st.DisplayName = disp;
                st.Category = cat.ToString();
                Today.Apps[key] = st;
            }
            st.DisplayName = disp;
            st.Category = cat.ToString();
            st.VisibleSeconds += deltaSec;
            if (isFocus) st.FocusSeconds += deltaSec;
            st.AreaShareAccum += share;
            st.SampleHits++;
            if (!string.IsNullOrEmpty(title)) st.LastTitle = title.Length > 80 ? title.Substring(0, 80) : title;
        }

        private void AppendTimeline(DateTime now, string kind, string focusApp, string summary, int winCount)
        {
            TimelineEntry e = new TimelineEntry();
            e.Time = now.ToString("HH:mm:ss");
            e.Kind = kind;
            e.FocusApp = focusApp;
            e.VisibleSummary = summary;
            e.WindowCount = winCount;
            Today.Timeline.Insert(0, e);
            if (Today.Timeline.Count > 240) Today.Timeline.RemoveAt(Today.Timeline.Count - 1);
        }

        private void AppendRollingSlice(long startSec, long endSec, string appName)
        {
            if (endSec <= startSec) return;
            if (_rollingEntSlices.Count > 0)
            {
                RollingSlice last = _rollingEntSlices[_rollingEntSlices.Count - 1];
                if (startSec - last.EndUnixSec <= 15)
                {
                    last.EndUnixSec = endSec;
                    return;
                }
            }
            _rollingEntSlices.Add(new RollingSlice(startSec, endSec, appName));
        }

        private void PruneRolling(long nowUnixSec)
        {
            long cutoff = nowUnixSec - Settings.RollingWindowMinutes * 60L;
            while (_rollingEntSlices.Count > 0 && _rollingEntSlices[0].EndUnixSec <= cutoff)
            {
                _rollingEntSlices.RemoveAt(0);
            }
        }

        public long GetRollingEntertainmentSeconds(long nowUnixSec)
        {
            PruneRolling(nowUnixSec);
            long windowStart = nowUnixSec - Settings.RollingWindowMinutes * 60L;
            long total = 0;
            for (int i = 0; i < _rollingEntSlices.Count; i++)
            {
                RollingSlice s = _rollingEntSlices[i];
                long a = Math.Max(s.StartUnixSec, windowStart);
                long b = Math.Min(s.EndUnixSec, nowUnixSec);
                if (b > a) total += (b - a);
            }
            return total;
        }

        private string BuildLiveStatus(DesktopScanResult scan, long rollSec, bool handwrite)
        {
            if (handwrite) return "手写学习中 · 今日 " + FormatDurationShort(Today.ActiveWallSeconds);
            if (rollSec >= Settings.RollingEntertainmentLimitMinutes * 60L * 2 / 3 && Settings.RollingGuardEnabled)
            {
                return string.Format("娱乐 {0}/{1}m · 同屏{2}窗",
                    rollSec / 60, Settings.RollingEntertainmentLimitMinutes, scan.DesktopActiveWindows.Count);
            }
            return string.Format("同屏 {0} 窗 · 今日 {1}",
                scan.DesktopActiveWindows.Count, FormatDurationShort(Today.ActiveWallSeconds));
        }

        public void FlushToDisk()
        {
            Storage.SaveDay(Today);
            Settings.SavedRollingSlices = new List<RollingSlice>(_rollingEntSlices);
            Storage.SaveSettings(Settings);
            _lastSaveTime = DateTime.Now;
        }

        private void MaybePeriodicSave(DateTime now)
        {
            if ((now - _lastSaveTime).TotalSeconds >= 60.0)
            {
                FlushToDisk();
            }
        }

        public PortraitSummary AnalyzeDay(DayStoreData day)
        {
            day.EnsureValid();
            PortraitSummary p = new PortraitSummary();
            p.DateKey = day.DateKey;
            p.ActiveWallSeconds = day.ActiveWallSeconds;
            p.IdleSeconds = day.IdleSeconds;
            p.LateNightSeconds = day.LateNightSeconds;
            p.MultiWindowSeconds = day.MultiWindowSeconds;
            p.LongestStretchSeconds = day.LongestStretchSeconds;
            p.SessionCount = day.SessionCount;

            long bestHourSec = 0;
            long bestEntHourSec = 0;
            for (int h = 0; h < 24; h++)
            {
                long s0 = day.HourlyCategorySec[h * 5 + 0];
                long s1 = day.HourlyCategorySec[h * 5 + 1];
                long s2 = day.HourlyCategorySec[h * 5 + 2];
                long s3 = day.HourlyCategorySec[h * 5 + 3];
                long s4 = day.HourlyCategorySec[h * 5 + 4];
                p.StudySeconds += s0;
                p.EntertainmentSeconds += s1;
                p.SocialSeconds += s2;
                p.GameSeconds += s3;
                p.OtherSeconds += s4;

                long sumH = s0 + s1 + s2 + s3 + s4;
                if (sumH > bestHourSec) { bestHourSec = sumH; p.PeakHour = h; }
                long entH = s1 + s3;
                if (entH > bestEntHourSec) { bestEntHourSec = entH; p.PeakEntertainmentHour = h; }
            }

            long denom = Math.Max(1L, p.ActiveWallSeconds);
            double studyRatio = (double)p.StudySeconds / denom;
            double entRatio = (double)(p.EntertainmentSeconds + p.GameSeconds) / denom;
            double multiRatio = (double)p.MultiWindowSeconds / denom;

            if (p.LateNightSeconds >= 900) p.Tags.Add("深夜熬夜用电脑");
            if (multiRatio >= 0.35 && p.ActiveWallSeconds >= 600) p.Tags.Add("多窗分屏高频协作");
            if (studyRatio >= 0.55 && p.ActiveWallSeconds >= 600) p.Tags.Add("深度专注创作型");
            if (entRatio >= 0.35 && (p.EntertainmentSeconds + p.GameSeconds) >= 900) p.Tags.Add("娱乐分心偏高");
            if (p.LongestStretchSeconds >= 7200) p.Tags.Add("连续久坐 >2h");
            if (p.Tags.Count == 0) p.Tags.Add("日常平稳用机");

            StringBuilder sb = new StringBuilder();
            sb.Append("电脑在座 ").Append(FormatDurationShort(p.ActiveWallSeconds));
            if (p.MultiWindowSeconds >= 60)
                sb.Append(string.Format("（同屏多窗占比 {0:0}%）", multiRatio * 100.0));
            if (p.PeakHour >= 0 && bestHourSec >= 300)
                sb.Append(string.Format("，活跃高峰 {0:00}:00–{1:00}:00", p.PeakHour, (p.PeakHour + 1) % 24));
            if (p.LateNightSeconds >= 300)
                sb.Append(string.Format("，{0:00}:{1:00}后熬夜 {2}", Settings.SleepTargetHour, Settings.SleepTargetMinute, FormatDurationShort(p.LateNightSeconds)));
            if (studyRatio >= 0.5 && p.StudySeconds >= 600)
                sb.Append(string.Format("；学习创作占 {0:0}%，保持节奏。", studyRatio * 100.0));
            else if (entRatio >= 0.4 && (p.EntertainmentSeconds + p.GameSeconds) >= 600)
                sb.Append(string.Format("；娱乐+游戏占 {0:0}%，注意收手。", entRatio * 100.0));
            else
                sb.Append("。");
            p.SummaryText = sb.ToString();
            return p;
        }

        public string ExportDayCsv(DayStoreData day)
        {
            string file = Path.Combine(Storage.ExportDir, "pc_usage_" + day.DateKey + "_" + DateTime.Now.ToString("HHmmss") + ".csv");
            StringBuilder sb = new StringBuilder();
            sb.AppendLine("应用名称,进程键,分类,桌面在用时长(分钟),焦点主用时长(分钟),平均占屏比(%),今日活跃总时长(分钟),最近窗口标题");
            List<AppDayStat> rows = new List<AppDayStat>(day.Apps.Values);
            rows.Sort(delegate (AppDayStat a, AppDayStat b) { return b.VisibleSeconds.CompareTo(a.VisibleSeconds); });
            double wallMin = day.ActiveWallSeconds / 60.0;
            foreach (AppDayStat r in rows)
            {
                double avgShare = r.SampleHits > 0 ? (r.AreaShareAccum / r.SampleHits) * 100.0 : 0.0;
                string safeName = (r.DisplayName ?? "").Replace(",", " ");
                string safeTitle = (r.LastTitle ?? "").Replace(",", " ").Replace("\"", "'");
                sb.AppendFormat("{0},{1},{2},{3:0.2},{4:0.2},{5:0.1},{6:0.1},\"{7}\"\r\n",
                    safeName, r.AppKey, CategoryMeta.Label(CategoryMeta.ParseOrOther(r.Category)),
                    r.VisibleSeconds / 60.0, r.FocusSeconds / 60.0, avgShare, wallMin, safeTitle);
            }
            File.WriteAllText(file, sb.ToString(), new UTF8Encoding(true));
            return file;
        }

        public static long ToUnixSec(DateTime dt)
        {
            return (long)(dt.ToUniversalTime() - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds;
        }

        public static string FormatDurationShort(long seconds)
        {
            if (seconds < 0) seconds = 0;
            long m = seconds / 60;
            long h = m / 60;
            long remM = m % 60;
            if (h > 0) return string.Format("{0}小时{1}分", h, remM);
            if (m > 0) return string.Format("{0}分钟", m);
            return string.Format("{0}秒", seconds);
        }
    }
}
