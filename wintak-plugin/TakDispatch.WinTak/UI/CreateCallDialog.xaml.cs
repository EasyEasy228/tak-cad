using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using TakDispatch.Core.Models;
using TakDispatch.WinTak.Services;

namespace TakDispatch.WinTak.UI
{
    public partial class CreateCallDialog : Window
    {
        private readonly List<UnitRowVm> _units;

        public string SelectedCategory { get; private set; } = "PATROL";
        public IncidentPriority SelectedPriority { get; private set; } = IncidentPriority.Normal;
        public string Notes => TxtNotes.Text?.Trim() ?? string.Empty;
        public List<string> SelectedUnitUids { get; } = new List<string>();

        public CreateCallDialog(double lat, double lon, string? linkedLabel, IEnumerable<UnitRowVm> availableUnits)
        {
            InitializeComponent();
            TxtCoords.Text = string.IsNullOrWhiteSpace(linkedLabel)
                ? $"Точка: {lat:F5}, {lon:F5}"
                : $"Цель: {linkedLabel} ({lat:F5}, {lon:F5})";

            _units = availableUnits.ToList();
            foreach (var u in _units)
            {
                LstUnits.Items.Add(new ListBoxItem
                {
                    Content = $"{u.Callsign} [{u.StatusLabel}] (АКБ {u.BatteryText})",
                    Tag = u.Uid
                });
            }
        }

        private void OnCategoryClick(object sender, RoutedEventArgs e)
        {
            if (sender is not Button btn || btn.Tag is not string cat) return;
            SelectedCategory = cat;
            UpdatePillRow(new[] { BtnCatPatrol, BtnCatContact, BtnCatMedevac, BtnCatRescue, BtnCatOther }, cat, "#3B82F6", "#60A5FA");
        }

        private void OnPriorityClick(object sender, RoutedEventArgs e)
        {
            if (sender is not Button btn || btn.Tag is not string raw) return;
            SelectedPriority = WireEnumCodec.ParsePriority(raw);
            var bg = SelectedPriority == IncidentPriority.Emergency ? "#B91C1C"
                : SelectedPriority == IncidentPriority.Urgent ? "#B45309" : "#3B82F6";
            var br = SelectedPriority == IncidentPriority.Emergency ? "#EF4444"
                : SelectedPriority == IncidentPriority.Urgent ? "#F59E0B" : "#60A5FA";
            UpdatePillRow(new[] { BtnPrioNormal, BtnPrioUrgent, BtnPrioEmergency }, raw, bg, br);
        }

        private static void UpdatePillRow(Button[] buttons, string activeTag, string activeBgHex, string activeBorderHex)
        {
            var actBg = new SolidColorBrush((Color)ColorConverter.ConvertFromString(activeBgHex));
            var actBr = new SolidColorBrush((Color)ColorConverter.ConvertFromString(activeBorderHex));
            var idleBg = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#202836"));
            var idleBr = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#2E3A4D"));
            var idleFg = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#9BAAC0"));

            foreach (var b in buttons)
            {
                var active = string.Equals(b.Tag as string, activeTag, StringComparison.Ordinal);
                b.Background = active ? actBg : idleBg;
                b.BorderBrush = active ? actBr : idleBr;
                b.Foreground = active ? Brushes.White : idleFg;
            }
        }

        private void OnCreateClick(object sender, RoutedEventArgs e)
        {
            SelectedUnitUids.Clear();
            foreach (var item in LstUnits.SelectedItems.OfType<ListBoxItem>())
            {
                if (item.Tag is string uid)
                    SelectedUnitUids.Add(uid);
            }
            DialogResult = true;
            Close();
        }

        private void OnCancelClick(object sender, RoutedEventArgs e)
        {
            DialogResult = false;
            Close();
        }
    }
}
