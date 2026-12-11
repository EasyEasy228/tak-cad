using System;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using TakDispatch.Core.Models;
using TakDispatch.WinTak.Services;

namespace TakDispatch.WinTak.UI
{
    public partial class BottomStripView : UserControl
    {
        public event Action? OpenPersonnelRequested;

        public BottomStripView()
        {
            InitializeComponent();
        }

        private DispatcherStateService? State =>
            (DataContext as BottomStripDockPane)?.State ?? DataContext as DispatcherStateService;

        private void OnFilterClick(object sender, RoutedEventArgs e)
        {
            if (State == null || sender is not Button btn || btn.Tag is not string tag) return;
            State.ActiveFilter = tag;

            var activeBg = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#3B82F6"));
            var activeBorder = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#60A5FA"));
            var idleBg = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#202836"));
            var idleBorder = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#2E3A4D"));

            foreach (var b in new[] { BtnFilterAll, BtnFilterUnverified, BtnFilterUnassigned, BtnFilterAssigned, BtnFilterEmergency, BtnFilterArchive })
            {
                var isAct = string.Equals(b.Tag as string, tag, StringComparison.Ordinal);
                b.Background = isAct ? activeBg : idleBg;
                b.BorderBrush = isAct ? activeBorder : idleBorder;
            }
        }

        private void OnCardClick(object sender, MouseButtonEventArgs e)
        {
            if (State == null || sender is not FrameworkElement fe || fe.DataContext is not IncidentCardVm card) return;
            State.SelectedIncident = card;
        }

        private void OnApproveClick(object sender, RoutedEventArgs e)
        {
            e.Handled = true;
            if (sender is Button btn && btn.Tag is string id)
                State?.ApproveIncident(id);
        }

        private void OnRejectClick(object sender, RoutedEventArgs e)
        {
            e.Handled = true;
            if (sender is Button btn && btn.Tag is string id)
                State?.RejectIncident(id);
        }

        private void OnQuickAssignClick(object sender, RoutedEventArgs e)
        {
            e.Handled = true;
            if (State == null || sender is not Button btn || btn.Tag is not string id) return;

            var ru = LocalizationService.Instance.IsRussian;
            var squads = State.GetSortedSquadsForIncident(id);
            var sorted = State.GetSortedPatrolUnitsForIncident(id);
            if (squads.Count == 0 && sorted.Count == 0)
            {
                var msg = ru
                    ? "Нет доступных отрядов или юнитов."
                    : "No available squads or units.";
                MessageBox.Show(msg, "TAK CAD", MessageBoxButton.OK, MessageBoxImage.Information);
                return;
            }

            var menu = new ContextMenu();

            // 1. Primary: Dispatch whole squads/groups in one click
            if (squads.Count > 0)
            {
                menu.Items.Add(new MenuItem
                {
                    Header = ru ? "— ОТРЯДЫ / ГРУППЫ —" : "— SQUADS / GROUPS —",
                    IsEnabled = false
                });
                for (var i = 0; i < squads.Count; i++)
                {
                    var sq = squads[i];
                    var star = i == 0 ? "★ " : "";
                    var distStr = sq.MinDistanceMeters < double.MaxValue
                        ? (sq.MinDistanceMeters >= 1000 ? $"{sq.MinDistanceMeters / 1000.0:F1} {(ru ? "км" : "km")}" : $"{sq.MinDistanceMeters:F0} {(ru ? "м" : "m")}")
                        : "—";
                    var lowBat = sq.HasLowBattery ? $" ⚠{sq.MinBattery}%" : "";
                    var busyTag = sq.AvailableCount == 0 ? (ru ? " [ЗАНЯТ]" : " [BUSY]") : "";
                    var mi = new MenuItem
                    {
                        Header = $"{star}{sq.SquadName} ({sq.UnitUids.Count} {(ru ? "чел." : "u.")} • {distStr}, ETA {sq.EtaText}{lowBat}){busyTag}"
                    };
                    var uids = sq.UnitUids;
                    mi.Click += (_, _) => State.AssignUnits(id, uids);
                    menu.Items.Add(mi);
                }
            }

            // 2. Vehicles submenu (attach a vehicle resource for MEDEVAC / tow / transport)
            var vehicles = State.GetSortedVehiclesForIncident(id);
            if (vehicles.Count > 0)
            {
                if (squads.Count > 0) menu.Items.Add(new Separator());
                var vehMenu = new MenuItem { Header = ru ? "Техника / транспорт ▸" : "Vehicles / transport ▸" };
                foreach (var (unit, distM, eta) in vehicles)
                {
                    var distStr = distM < double.MaxValue
                        ? (distM >= 1000 ? $"{distM / 1000.0:F1} {(ru ? "км" : "km")}" : $"{distM:F0} {(ru ? "м" : "m")}")
                        : "—";
                    var mi = new MenuItem { Header = $"🚗 {unit.Callsign} ({distStr}, ETA {eta})" };
                    var uid = unit.Uid;
                    mi.Click += (_, _) => State.AssignUnits(id, new[] { uid });
                    vehMenu.Items.Add(mi);
                }
                menu.Items.Add(vehMenu);
            }

            // 3. Secondary submenu: Individual units (e.g. phone EUD or specific member)
            if (sorted.Count > 0)
            {
                if (squads.Count > 0 && vehicles.Count == 0) menu.Items.Add(new Separator());
                var indivMenu = new MenuItem { Header = ru ? "Отдельные юниты ▸" : "Individual units ▸" };
                for (var i = 0; i < sorted.Count; i++)
                {
                    var (unit, distM, eta) = sorted[i];
                    var distStr = distM < double.MaxValue
                        ? (distM >= 1000 ? $"{distM / 1000.0:F1} km" : $"{distM:F0} m")
                        : "—";
                    var lowBat = unit.Model.DispatchUnit.Battery.HasValue && unit.Model.DispatchUnit.Battery.Value < 20 ? " ⚠" : "";
                    var mi = new MenuItem { Header = $"{unit.Callsign} [{unit.StatusLabel}] ({distStr}, ETA {eta} | {unit.BatteryText}{lowBat})" };
                    var uid = unit.Uid;
                    mi.Click += (_, _) => State.AssignUnits(id, new[] { uid });
                    indivMenu.Items.Add(mi);
                }
                menu.Items.Add(indivMenu);
            }

            menu.PlacementTarget = btn;
            menu.IsOpen = true;
        }

        private void OnQuickUnassignClick(object sender, RoutedEventArgs e)
        {
            e.Handled = true;
            if (State == null || sender is not Button btn || btn.Tag is not string id) return;
            var card = State.ActiveIncidents.FirstOrDefault(c => c.Id == id);
            if (card == null || card.Model.Incident.AssignedUnits.Count == 0) return;

            var ru = LocalizationService.Instance.IsRussian;
            var assigned = card.Model.Incident.AssignedUnits.ToList();
            var menu = new ContextMenu();

            // Option 1: Unassign everyone
            var allMi = new MenuItem
            {
                Header = ru ? $"✕ Снять ВСЕХ ({assigned.Count})" : $"✕ Unassign ALL ({assigned.Count})"
            };
            allMi.Click += (_, _) => State.UnassignUnits(id, assigned);
            menu.Items.Add(allMi);
            menu.Items.Add(new Separator());

            // Option 2: Unassign by squad
            var bySquad = assigned
                .GroupBy(uid =>
                {
                    var row = State.Units.FirstOrDefault(u => u.Uid == uid);
                    return row?.SquadName ?? "SOLO";
                }, StringComparer.OrdinalIgnoreCase)
                .ToList();

            foreach (var grp in bySquad)
            {
                var grpUids = grp.ToList();
                if (grpUids.Count >= 2 && grp.Key != "SOLO")
                {
                    var sqMi = new MenuItem
                    {
                        Header = ru ? $"Снять отряд {grp.Key} ({grpUids.Count})" : $"Unassign squad {grp.Key} ({grpUids.Count})"
                    };
                    sqMi.Click += (_, _) => State.UnassignUnits(id, grpUids);
                    menu.Items.Add(sqMi);
                }
                else
                {
                    foreach (var uid in grpUids)
                    {
                        var cs = State.ResolveCallsign(uid);
                        var uMi = new MenuItem { Header = ru ? $"Снять {cs}" : $"Unassign {cs}" };
                        var capturedUid = uid;
                        uMi.Click += (_, _) => State.UnassignUnits(id, new[] { capturedUid });
                        menu.Items.Add(uMi);
                    }
                }
            }

            menu.PlacementTarget = btn;
            menu.IsOpen = true;
        }

        private void OnSquadPillClick(object sender, RoutedEventArgs e)
        {
            if (State == null || sender is not Button btn || btn.Tag is not SquadBarItem item) return;
            State.FocusPointOnMap(item.LeadLat, item.LeadLon);
        }

        private void OnAddNoteClick(object sender, RoutedEventArgs e)
        {
            e.Handled = true;
            if (State == null || sender is not Button btn || btn.Tag is not string id) return;
            var ru = LocalizationService.Instance.IsRussian;

            var dlg = new Window
            {
                Title = ru ? $"Доклад диспетчера — {id}" : $"Dispatcher note — {id}",
                Width = 420,
                Height = 165,
                Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#0E121A")),
                Foreground = Brushes.White,
                WindowStartupLocation = WindowStartupLocation.CenterOwner,
                ResizeMode = ResizeMode.NoResize
            };
            var owner = Window.GetWindow(this);
            if (owner != null) dlg.Owner = owner;

            var panel = new StackPanel { Margin = new Thickness(12) };
            panel.Children.Add(new TextBlock
            {
                Text = ru ? "Текст ориентировки / доклада для бойцов:" : "Note / update for assigned units:",
                Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#9BAAC0")),
                FontSize = 12,
                Margin = new Thickness(0, 0, 0, 6)
            });
            var tb = new TextBox
            {
                Style = null,
                Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#141A26")),
                Foreground = Brushes.White,
                CaretBrush = Brushes.White,
                BorderBrush = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#3B82F6")),
                BorderThickness = new Thickness(1),
                Padding = new Thickness(8, 6, 8, 6),
                FontSize = 13
            };
            panel.Children.Add(tb);

            var btnRow = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 10, 0, 0) };
            var okBtn = new Button
            {
                Content = ru ? "ОТПРАВИТЬ" : "SEND",
                Padding = new Thickness(14, 5, 14, 5),
                Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#3B82F6")),
                Foreground = Brushes.White,
                BorderThickness = new Thickness(0),
                Cursor = Cursors.Hand,
                IsDefault = true
            };
            okBtn.Click += (_, _) => { dlg.DialogResult = true; dlg.Close(); };
            btnRow.Children.Add(okBtn);
            panel.Children.Add(btnRow);
            dlg.Content = panel;
            dlg.Loaded += (_, _) => tb.Focus();

            if (dlg.ShowDialog() == true && !string.IsNullOrWhiteSpace(tb.Text))
            {
                State.AddDispatcherNote(id, tb.Text);
            }
        }

        private void OnForceCloseClick(object sender, RoutedEventArgs e)
        {
            e.Handled = true;
            if (sender is Button btn && btn.Tag is string id)
                State?.CloseIncident(id);
        }

        private static readonly System.Collections.Generic.HashSet<string> AllowedVideoSchemes =
            new System.Collections.Generic.HashSet<string>(StringComparer.OrdinalIgnoreCase) { "http", "https", "rtsp", "rtsps" };

        private static bool IsSafeVideoUrl(string? url, out Uri? safeUri)
        {
            safeUri = null;
            if (string.IsNullOrWhiteSpace(url)) return false;
            if (!Uri.TryCreate(url!.Trim(), UriKind.Absolute, out var uri)) return false;
            if (uri.IsFile || uri.IsUnc) return false;
            if (string.IsNullOrWhiteSpace(uri.Host)) return false;
            if (!AllowedVideoSchemes.Contains(uri.Scheme)) return false;
            safeUri = uri;
            return true;
        }

        private void OnOpenVideoClick(object sender, RoutedEventArgs e)
        {
            e.Handled = true;
            if (sender is Button btn && btn.Tag is string url && IsSafeVideoUrl(url, out var safeUri) && safeUri != null)
            {
                try { System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(safeUri.AbsoluteUri) { UseShellExecute = true }); }
                catch { }
            }
        }

        private void OnMeshToggleClick(object sender, RoutedEventArgs e)
        {
            if (State == null) return;
            State.CompactMeshMode = !State.CompactMeshMode;
            BtnMeshToggle.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString(State.CompactMeshMode ? "#B45309" : "#202836"));
            BtnMeshToggle.BorderBrush = new SolidColorBrush((Color)ColorConverter.ConvertFromString(State.CompactMeshMode ? "#F59E0B" : "#2E3A4D"));
        }

        private void OnExportAarClick(object sender, RoutedEventArgs e)
        {
            if (State == null) return;
            AarReportExporter.ExportHtmlReport(State.ActiveIncidents, State.ArchivedIncidents, State.Units, LocalizationService.Instance.IsRussian);
        }

        private void OnToggleLangClick(object sender, RoutedEventArgs e) =>
            LocalizationService.Instance.ToggleLanguage();

        private void OnMergeDuplicateClick(object sender, RoutedEventArgs e)
        {
            if (State == null) return;
            var primary = State.SelectedIncident;
            if (primary == null)
            {
                MessageBox.Show("Сначала выберите основной инцидент кликом по карточке.", "TAK Dispatch", MessageBoxButton.OK, MessageBoxImage.Information);
                return;
            }

            var candidates = State.VisibleIncidents.Where(i => i.Id != primary.Id).ToList();
            if (candidates.Count == 0)
            {
                MessageBox.Show("Нет других активных инцидентов для объединения.", "TAK Dispatch", MessageBoxButton.OK, MessageBoxImage.Information);
                return;
            }

            if (sender is Button btn)
            {
                var menu = new ContextMenu();
                foreach (var dup in candidates)
                {
                    var mi = new MenuItem { Header = $"Влить {dup.Id} ({dup.Category}) → {primary.Id}" };
                    var dupId = dup.Id;
                    mi.Click += (_, _) => State.MergeDuplicates(primary.Id, dupId);
                    menu.Items.Add(mi);
                }
                menu.PlacementTarget = btn;
                menu.IsOpen = true;
            }
        }

        private void OnCreateFromMapClick(object sender, RoutedEventArgs e)
        {
            if (DataContext is not BottomStripDockPane pane) return;
            var armed = pane.Runtime.ToggleMapPickMode();
            TxtCreateFromMap.Text = armed
                ? LocalizationService.Instance.BtnClickMapPrompt
                : LocalizationService.Instance.BtnCreateFromMap;
            BtnCreateFromMap.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString(armed ? "#B45309" : "#14532D"));
            BtnCreateFromMap.BorderBrush = new SolidColorBrush((Color)ColorConverter.ConvertFromString(armed ? "#F59E0B" : "#22C55E"));
        }

        private void OnOpenBoardClick(object sender, RoutedEventArgs e)
        {
            if (DataContext is BottomStripDockPane pane)
                pane.Runtime.ShowIncidentBoardWindow();
        }

        private void OnOpenPersonnelClick(object sender, RoutedEventArgs e)
        {
            if (DataContext is BottomStripDockPane pane)
                pane.Runtime.ShowPersonnelWindow();
            else
                OpenPersonnelRequested?.Invoke();
        }
    }
}
