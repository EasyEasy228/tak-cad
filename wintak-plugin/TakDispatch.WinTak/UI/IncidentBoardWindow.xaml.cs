using System;
using System.Windows;
using System.Windows.Data;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using TakDispatch.WinTak.Services;

namespace TakDispatch.WinTak.UI
{
    public partial class IncidentBoardWindow : Window
    {
        private readonly DispatcherTimer _clockTimer;
        private bool _isFullscreen;

        public IncidentBoardWindow(DispatcherStateService state)
        {
            InitializeComponent();
            DataContext = state;

            _clockTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
            _clockTimer.Tick += (_, _) => TxtClock.Text = DateTime.Now.ToString("HH:mm:ss");
            TxtClock.Text = DateTime.Now.ToString("HH:mm:ss");
            _clockTimer.Start();

            Closed += (_, _) => _clockTimer.Stop();
        }

        private void OnModeActiveClick(object sender, RoutedEventArgs e)
        {
            IncidentsWall.SetBinding(System.Windows.Controls.ItemsControl.ItemsSourceProperty, new Binding("ActiveIncidents"));
            SetActiveTabStyle(true);
        }

        private void OnModeArchiveClick(object sender, RoutedEventArgs e)
        {
            IncidentsWall.SetBinding(System.Windows.Controls.ItemsControl.ItemsSourceProperty, new Binding("ArchivedIncidents"));
            SetActiveTabStyle(false);
        }

        private void SetActiveTabStyle(bool activeSelected)
        {
            var actBg = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#3B82F6"));
            var actBr = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#60A5FA"));
            var idleBg = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#202836"));
            var idleBr = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#2E3A4D"));

            BtnTabActive.Background = activeSelected ? actBg : idleBg;
            BtnTabActive.BorderBrush = activeSelected ? actBr : idleBr;
            BtnTabArchive.Background = activeSelected ? idleBg : actBg;
            BtnTabArchive.BorderBrush = activeSelected ? idleBr : actBr;
        }

        private void OnToggleFullscreenClick(object sender, RoutedEventArgs e) => ToggleFullscreen();

        private void OnWindowKeyDown(object sender, KeyEventArgs e)
        {
            if (e.Key == Key.F11)
            {
                ToggleFullscreen();
            }
            else if (e.Key == Key.Escape && _isFullscreen)
            {
                ToggleFullscreen();
            }
        }

        private void ToggleFullscreen()
        {
            _isFullscreen = !_isFullscreen;
            if (_isFullscreen)
            {
                WindowStyle = WindowStyle.None;
                WindowState = WindowState.Maximized;
                BtnFullscreen.Content = "ВЫЙТИ (ESC)";
            }
            else
            {
                WindowStyle = WindowStyle.SingleBorderWindow;
                WindowState = WindowState.Normal;
                BtnFullscreen.Content = "ТВ / F11";
            }
        }
    }
}
