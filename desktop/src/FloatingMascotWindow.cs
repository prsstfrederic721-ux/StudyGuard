using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace StudyGuardPC
{
    public static class AssetLoader
    {
        public static BitmapImage LoadPng(string path)
        {
            if (!File.Exists(path)) return null;
            BitmapImage bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.UriSource = new Uri(path, UriKind.Absolute);
            bmp.EndInit();
            bmp.Freeze();
            return bmp;
        }
    }

    /// <summary>
    /// 始终悬浮在屏幕前方的轻量 Q 版「时洄」桌面助手：
    /// - WS_EX_NOACTIVATE + WS_EX_TOOLWINDOW：不抢占前台软件/游戏焦点，不污染 Alt+Tab；
    /// - 单击直达数据画像与设置，按住任意拖动并记忆坐标，右键呼出快捷菜单；
    /// - 静态贴图零循环动画，闲置自动降透明度，CPU 占用 0%。
    /// </summary>
    public class FloatingMascotWindow : Window
    {
        private const int GWL_EXSTYLE = -20;
        private const int WS_EX_TOOLWINDOW = 0x00000080;
        private const int WS_EX_NOACTIVATE = 0x08000000;

        [DllImport("user32.dll")] private static extern int GetWindowLong(IntPtr hWnd, int nIndex);
        [DllImport("user32.dll")] private static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);

        private readonly BitmapImage _imgNormal;
        private readonly BitmapImage _imgWarn;
        private readonly BitmapImage _imgStrict;

        private readonly Image _spriteImage;
        private readonly Border _pillBorder;
        private readonly TextBlock _pillText;

        private Point _mouseDownScreen;
        private double _startLeft;
        private double _startTop;
        private bool _dragging;
        private bool _moved;
        private double _idleOpacity = 0.78;
        private MascotMood _currentMood = MascotMood.Normal;
        private DateTime _hiddenUntil = DateTime.MinValue;
        private readonly DispatcherTimer _restoreTimer;

        public event Action OpenDashboardRequested;
        public event Action ToggleHandwriteRequested;
        public event Action ExitRequested;
        public event Action<double, double> PositionSaved;

        public FloatingMascotWindow(string assetsDir, PcSettings settings)
        {
            _imgNormal = AssetLoader.LoadPng(Path.Combine(assetsDir, "chibi_normal.png"));
            _imgWarn = AssetLoader.LoadPng(Path.Combine(assetsDir, "chibi_warn.png"));
            _imgStrict = AssetLoader.LoadPng(Path.Combine(assetsDir, "chibi_strict.png"));

            Title = "学习监督-时洄悬浮";
            WindowStyle = WindowStyle.None;
            AllowsTransparency = true;
            Background = Brushes.Transparent;
            Topmost = true;
            ShowInTaskbar = false;
            ResizeMode = ResizeMode.NoResize;
            SizeToContent = SizeToContent.WidthAndHeight;

            StackPanel root = new StackPanel();
            root.Orientation = Orientation.Vertical;
            root.HorizontalAlignment = HorizontalAlignment.Center;

            _spriteImage = new Image();
            _spriteImage.Source = _imgNormal;
            _spriteImage.Stretch = Stretch.Uniform;
            RenderOptions.SetBitmapScalingMode(_spriteImage, BitmapScalingMode.HighQuality);
            root.Children.Add(_spriteImage);

            _pillText = new TextBlock();
            _pillText.Foreground = Brushes.White;
            _pillText.FontFamily = new FontFamily("Microsoft YaHei UI");
            _pillText.FontSize = 10.5;
            _pillText.FontWeight = FontWeights.SemiBold;
            _pillText.HorizontalAlignment = HorizontalAlignment.Center;

            _pillBorder = new Border();
            _pillBorder.CornerRadius = new CornerRadius(9);
            _pillBorder.Background = new SolidColorBrush(Color.FromArgb(220, 20, 26, 44));
            _pillBorder.BorderBrush = new SolidColorBrush(Color.FromRgb(200, 32, 42));
            _pillBorder.BorderThickness = new Thickness(1);
            _pillBorder.Padding = new Thickness(7, 2, 7, 2);
            _pillBorder.Margin = new Thickness(0, 2, 0, 0);
            _pillBorder.HorizontalAlignment = HorizontalAlignment.Center;
            _pillBorder.Visibility = Visibility.Collapsed;
            _pillBorder.Child = _pillText;
            root.Children.Add(_pillBorder);

            Content = root;
            Cursor = Cursors.Hand;

            BuildContextMenu();
            ApplySettings(settings, true);

            MouseLeftButtonDown += OnMouseDown;
            MouseMove += OnMouseMove;
            MouseLeftButtonUp += OnMouseUp;
            MouseEnter += delegate { Opacity = 1.0; if (!string.IsNullOrEmpty(_pillText.Text)) _pillBorder.Visibility = Visibility.Visible; };
            MouseLeave += delegate
            {
                if (_currentMood == MascotMood.Normal)
                {
                    Opacity = _idleOpacity;
                    _pillBorder.Visibility = Visibility.Collapsed;
                }
            };

            _restoreTimer = new DispatcherTimer();
            _restoreTimer.Interval = TimeSpan.FromSeconds(15);
            _restoreTimer.Tick += delegate
            {
                if (_hiddenUntil != DateTime.MinValue && DateTime.Now >= _hiddenUntil)
                {
                    _hiddenUntil = DateTime.MinValue;
                    _restoreTimer.Stop();
                    if (!IsVisible) Show();
                }
            };
        }

        protected override void OnSourceInitialized(EventArgs e)
        {
            base.OnSourceInitialized(e);
            IntPtr hwnd = new WindowInteropHelper(this).Handle;
            int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
            SetWindowLong(hwnd, GWL_EXSTYLE, ex | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
        }

        private void BuildContextMenu()
        {
            ContextMenu cm = new ContextMenu();
            MenuItem miOpen = new MenuItem();
            miOpen.Header = "打开数据画像与设置";
            miOpen.Click += delegate { if (OpenDashboardRequested != null) OpenDashboardRequested(); };

            MenuItem miHand = new MenuItem();
            miHand.Header = "开启/关闭 手写学习模式 (60分)";
            miHand.Click += delegate { if (ToggleHandwriteRequested != null) ToggleHandwriteRequested(); };

            MenuItem miHide = new MenuItem();
            miHide.Header = "暂隐悬浮形象 30 分钟";
            miHide.Click += delegate
            {
                _hiddenUntil = DateTime.Now.AddMinutes(30);
                Hide();
                _restoreTimer.Start();
            };

            MenuItem miExit = new MenuItem();
            miExit.Header = "退出电脑学习监督";
            miExit.Click += delegate { if (ExitRequested != null) ExitRequested(); };

            cm.Items.Add(miOpen);
            cm.Items.Add(miHand);
            cm.Items.Add(miHide);
            cm.Items.Add(new Separator());
            cm.Items.Add(miExit);
            ContextMenu = cm;
        }

        public void ApplySettings(PcSettings s, bool applyPosition)
        {
            int sz = Math.Max(48, Math.Min(128, s.FloatingSizePx));
            _spriteImage.Width = sz;
            _spriteImage.Height = sz;
            _idleOpacity = Math.Max(0.3, Math.Min(1.0, s.FloatingIdleOpacity));
            if (_currentMood == MascotMood.Normal && !IsMouseOver) Opacity = _idleOpacity;

            if (applyPosition)
            {
                Rect wa = SystemParameters.WorkArea;
                if (s.FloatingLeft >= wa.Left - 40 && s.FloatingLeft <= wa.Right - 30 &&
                    s.FloatingTop >= wa.Top - 20 && s.FloatingTop <= wa.Bottom - 30)
                {
                    Left = s.FloatingLeft;
                    Top = s.FloatingTop;
                }
                else
                {
                    Left = wa.Right - sz - 24;
                    Top = wa.Bottom - sz - 64;
                }
            }

            if (s.FloatingEnabled && DateTime.Now >= _hiddenUntil)
            {
                if (!IsVisible) Show();
            }
            else
            {
                if (IsVisible) Hide();
            }
        }

        public void ResetToCorner(PcSettings s)
        {
            _hiddenUntil = DateTime.MinValue;
            _restoreTimer.Stop();
            Rect wa = SystemParameters.WorkArea;
            int sz = Math.Max(48, Math.Min(128, s.FloatingSizePx));
            Left = wa.Right - sz - 24;
            Top = wa.Bottom - sz - 64;
            if (PositionSaved != null) PositionSaved(Left, Top);
            if (s.FloatingEnabled && !IsVisible) Show();
        }

        public void RestoreNow(PcSettings s)
        {
            _hiddenUntil = DateTime.MinValue;
            _restoreTimer.Stop();
            if (s.FloatingEnabled && !IsVisible) Show();
        }

        public void UpdateMoodAndStatus(MascotMood mood, string shortPill)
        {
            _currentMood = mood;
            _pillText.Text = shortPill ?? "";
            switch (mood)
            {
                case MascotMood.Strict:
                    _spriteImage.Source = _imgStrict ?? _imgNormal;
                    _pillBorder.BorderBrush = new SolidColorBrush(Color.FromRgb(239, 68, 68));
                    _pillBorder.Visibility = Visibility.Visible;
                    Opacity = 1.0;
                    break;
                case MascotMood.Warn:
                    _spriteImage.Source = _imgWarn ?? _imgNormal;
                    _pillBorder.BorderBrush = new SolidColorBrush(Color.FromRgb(245, 158, 11));
                    _pillBorder.Visibility = Visibility.Visible;
                    Opacity = 1.0;
                    break;
                default:
                    _spriteImage.Source = _imgNormal;
                    _pillBorder.BorderBrush = new SolidColorBrush(Color.FromRgb(52, 211, 153));
                    if (!IsMouseOver)
                    {
                        _pillBorder.Visibility = Visibility.Collapsed;
                        Opacity = _idleOpacity;
                    }
                    break;
            }
        }

        private void OnMouseDown(object sender, MouseButtonEventArgs e)
        {
            _dragging = true;
            _moved = false;
            _mouseDownScreen = PointToScreen(e.GetPosition(this));
            _startLeft = Left;
            _startTop = Top;
            CaptureMouse();
        }

        private void OnMouseMove(object sender, MouseEventArgs e)
        {
            if (!_dragging) return;
            Point cur = PointToScreen(e.GetPosition(this));
            double dx = cur.X - _mouseDownScreen.X;
            double dy = cur.Y - _mouseDownScreen.Y;
            if (!_moved && (Math.Abs(dx) > 5 || Math.Abs(dy) > 5)) _moved = true;
            if (_moved)
            {
                // 按当前 DPI 换算屏幕像素到 WPF 逻辑坐标
                Matrix m = PresentationSource.FromVisual(this).CompositionTarget.TransformFromDevice;
                Left = _startLeft + dx * m.M11;
                Top = _startTop + dy * m.M22;
            }
        }

        private void OnMouseUp(object sender, MouseButtonEventArgs e)
        {
            if (!_dragging) return;
            _dragging = false;
            ReleaseMouseCapture();
            if (_moved)
            {
                if (PositionSaved != null) PositionSaved(Left, Top);
            }
            else
            {
                if (OpenDashboardRequested != null) OpenDashboardRequested();
            }
        }
    }

    /// <summary>
    /// 轻量右上角不抢焦点提醒横幅（12 秒自动关闭）。
    /// </summary>
    public class ToastBannerWindow : Window
    {
        private const int GWL_EXSTYLE = -20;
        private const int WS_EX_TOOLWINDOW = 0x00000080;
        private const int WS_EX_NOACTIVATE = 0x08000000;
        [DllImport("user32.dll")] private static extern int GetWindowLong(IntPtr hWnd, int nIndex);
        [DllImport("user32.dll")] private static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);

        public ToastBannerWindow(string assetsDir, string title, string body, Action onOpenDashboard)
        {
            WindowStyle = WindowStyle.None;
            AllowsTransparency = true;
            Background = Brushes.Transparent;
            Topmost = true;
            ShowInTaskbar = false;
            SizeToContent = SizeToContent.WidthAndHeight;

            Border card = new Border();
            card.Width = 360;
            card.CornerRadius = new CornerRadius(14);
            card.Background = new SolidColorBrush(Color.FromArgb(245, 22, 29, 48));
            card.BorderBrush = new SolidColorBrush(Color.FromRgb(239, 68, 68));
            card.BorderThickness = new Thickness(1.5);
            card.Padding = new Thickness(14);

            Grid g = new Grid();
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            Image img = new Image();
            img.Source = AssetLoader.LoadPng(Path.Combine(assetsDir, "chibi_strict.png"));
            img.Width = 64;
            img.Height = 64;
            img.Margin = new Thickness(0, 0, 12, 0);
            RenderOptions.SetBitmapScalingMode(img, BitmapScalingMode.HighQuality);
            Grid.SetColumn(img, 0);
            g.Children.Add(img);

            StackPanel sp = new StackPanel();
            sp.Orientation = Orientation.Vertical;
            Grid.SetColumn(sp, 1);

            TextBlock t1 = new TextBlock();
            t1.Text = title;
            t1.Foreground = new SolidColorBrush(Color.FromRgb(252, 165, 165));
            t1.FontFamily = new FontFamily("Microsoft YaHei UI");
            t1.FontSize = 14;
            t1.FontWeight = FontWeights.Bold;
            sp.Children.Add(t1);

            TextBlock t2 = new TextBlock();
            t2.Text = body;
            t2.TextWrapping = TextWrapping.Wrap;
            t2.Foreground = new SolidColorBrush(Color.FromRgb(226, 232, 240));
            t2.FontFamily = new FontFamily("Microsoft YaHei UI");
            t2.FontSize = 12;
            t2.Margin = new Thickness(0, 4, 0, 10);
            sp.Children.Add(t2);

            StackPanel btns = new StackPanel();
            btns.Orientation = Orientation.Horizontal;

            Button bClose = new Button();
            bClose.Content = "知道了";
            bClose.Padding = new Thickness(12, 4, 12, 4);
            bClose.Background = new SolidColorBrush(Color.FromRgb(200, 32, 42));
            bClose.Foreground = Brushes.White;
            bClose.BorderThickness = new Thickness(0);
            bClose.Click += delegate { Close(); };

            Button bDash = new Button();
            bDash.Content = "查看时间画像";
            bDash.Margin = new Thickness(8, 0, 0, 0);
            bDash.Padding = new Thickness(10, 4, 10, 4);
            bDash.Background = new SolidColorBrush(Color.FromRgb(37, 46, 74));
            bDash.Foreground = Brushes.White;
            bDash.BorderThickness = new Thickness(0);
            bDash.Click += delegate { Close(); if (onOpenDashboard != null) onOpenDashboard(); };

            btns.Children.Add(bClose);
            btns.Children.Add(bDash);
            sp.Children.Add(btns);
            g.Children.Add(sp);
            card.Child = g;
            Content = card;

            Rect wa = SystemParameters.WorkArea;
            Left = wa.Right - 384;
            Top = wa.Top + 20;

            DispatcherTimer autoClose = new DispatcherTimer();
            autoClose.Interval = TimeSpan.FromSeconds(12);
            autoClose.Tick += delegate { autoClose.Stop(); Close(); };
            autoClose.Start();
        }

        protected override void OnSourceInitialized(EventArgs e)
        {
            base.OnSourceInitialized(e);
            IntPtr hwnd = new WindowInteropHelper(this).Handle;
            int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
            SetWindowLong(hwnd, GWL_EXSTYLE, ex | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
        }
    }
}
