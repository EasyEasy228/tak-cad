using System;
using System.ComponentModel.Composition;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Threading;
using Prism.Mef.Modularity;
using Prism.Modularity;
using TakDispatch.Core.Models;
using TakDispatch.WinTak.Services;
using TakDispatch.WinTak.UI;
using WinTak.Common.Services;
using WinTak.CursorOnTarget.Services;
using WinTak.Display;
using WinTak.Framework;
using WinTak.Framework.Docking;
using WinTak.Framework.Docking.Attributes;
using WinTak.Framework.Tools.Attributes;
using Button = WinTak.Framework.Tools.Button;

[assembly: TakSdkVersion("5.8.0.150")]
[assembly: PluginDescription("TAK CAD — система диспетчеризации (CoT)")]
[assembly: TakVariant("All")]

namespace TakDispatch.WinTak
{
    [Export(typeof(TakDispatchRuntime))]
    [PartCreationPolicy(CreationPolicy.Shared)]
    public sealed class TakDispatchRuntime : IDisposable
    {
        private readonly WinTakCotBridge _cotBridge;
        private readonly IMapViewController _mapController;
        private readonly DispatcherTimer _timer;
        private PersonnelWindow? _personnelWindow;
        private IncidentBoardWindow? _boardWindow;
        private bool _mapPickMode;

        public DispatcherStateService State { get; } = new DispatcherStateService();

        [ImportingConstructor]
        public TakDispatchRuntime(
            ICotMessageReceiver receiver,
            ICotMessageSender sender,
            ICommunicationService comms,
            IMapViewController mapController)
        {
            _mapController = mapController;
            _cotBridge = new WinTakCotBridge(receiver, sender, comms, mapController, State);
            _cotBridge.Start();

            _mapController.MapMouseUp += OnMapMouseUp;
            _mapController.MapClick += OnMapClickForPick;
            _mapController.ItemClick += OnMapClickForPick;

            _timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
            _timer.Tick += (_, _) => State.TickTimers();
            _timer.Start();
        }

        public void ShowPersonnelWindow()
        {
            Application.Current?.Dispatcher.BeginInvoke(new Action(() =>
            {
                if (_personnelWindow == null || !_personnelWindow.IsLoaded)
                {
                    _personnelWindow = new PersonnelWindow(State);
                    _personnelWindow.Closed += (_, _) => _personnelWindow = null;
                    _personnelWindow.Show();
                }
                else
                {
                    _personnelWindow.Activate();
                }
            }));
        }

        public void ShowIncidentBoardWindow()
        {
            Application.Current?.Dispatcher.BeginInvoke(new Action(() =>
            {
                if (_boardWindow == null || !_boardWindow.IsLoaded)
                {
                    _boardWindow = new IncidentBoardWindow(State);
                    _boardWindow.Closed += (_, _) => _boardWindow = null;
                    _boardWindow.Show();
                }
                else
                {
                    _boardWindow.Activate();
                }
            }));
        }

        public bool ToggleMapPickMode()
        {
            _mapPickMode = !_mapPickMode;
            return _mapPickMode;
        }

        private void OnMapClickForPick(object? sender, MapMouseEventArgs e)
        {
            if (!_mapPickMode || e.WorldLocation == null) return;
            _mapPickMode = false;

            var lat = e.WorldLocation.Latitude;
            var lon = e.WorldLocation.Longitude;
            string? linkedUid = null;
            string? linkedLabel = null;
            if (e.Item is global::WinTak.Graphics.MapItem mi && !string.IsNullOrWhiteSpace(mi.Uid))
            {
                linkedUid = mi.Uid;
                linkedLabel = State.ResolveCallsign(mi.Uid);
            }

            Application.Current?.Dispatcher.BeginInvoke(new Action(() =>
            {
                var dlg = new CreateCallDialog(lat, lon, linkedLabel, State.Units);
                if (Application.Current?.MainWindow != null)
                    dlg.Owner = Application.Current.MainWindow;
                if (dlg.ShowDialog() == true)
                {
                    State.CreateDispatcherIncident(
                        dlg.SelectedCategory,
                        dlg.SelectedPriority,
                        lat,
                        lon,
                        dlg.Notes,
                        linkedUid,
                        dlg.SelectedUnitUids);
                }
            }));
        }

        private void OnMapMouseUp(object? sender, MapMouseEventArgs e)
        {
            if (e.Button != MouseButton.Right || e.WorldLocation == null) return;
            if ((Keyboard.Modifiers & ModifierKeys.Shift) == 0) return; // Shift+RMB opens TAK Dispatch map menu without blocking WinTAK wheel

            var lat = e.WorldLocation.Latitude;
            var lon = e.WorldLocation.Longitude;
            string? linkedUid = null;
            if (e.Item is global::WinTak.Graphics.MapItem mi && !string.IsNullOrWhiteSpace(mi.Uid))
                linkedUid = mi.Uid;

            Application.Current?.Dispatcher.BeginInvoke(new Action(() =>
            {
                var menu = new ContextMenu();
                var createNormal = new MenuItem { Header = $"TAK Dispatch: Создать вызов ({lat:F5}, {lon:F5})" };
                createNormal.Click += (_, _) => State.CreateDispatcherIncident("PATROL", IncidentPriority.Normal, lat, lon, "Создано с карты WinTAK", linkedUid);
                menu.Items.Add(createNormal);

                var createUrgent = new MenuItem { Header = "TAK Dispatch: Срочный вызов (URGENT)" };
                createUrgent.Click += (_, _) => State.CreateDispatcherIncident("CONTACT", IncidentPriority.Urgent, lat, lon, "Срочный вызов с карты WinTAK", linkedUid);
                menu.Items.Add(createUrgent);

                var createSos = new MenuItem { Header = "TAK Dispatch: Экстренный SOS (MEDEVAC)" };
                createSos.Click += (_, _) => State.CreateDispatcherIncident("MEDEVAC", IncidentPriority.Emergency, lat, lon, "Экстренный вызов с карты WinTAK", linkedUid);
                menu.Items.Add(createSos);

                menu.IsOpen = true;
            }));
        }

        public void Dispose()
        {
            _timer.Stop();
            _mapController.MapMouseUp -= OnMapMouseUp;
            _mapController.MapClick -= OnMapClickForPick;
            _mapController.ItemClick -= OnMapClickForPick;
            _cotBridge.Dispose();
        }
    }

    [DockPane(ID, "TAK CAD", Content = typeof(BottomStripView), DockLocation = DockLocation.Bottom, PreferredHeight = 215, AllowReopenOnRestart = true)]
    public sealed class BottomStripDockPane : DockPane
    {
        public const string ID = "TakDispatch_BottomStripDockPane";

        [ImportingConstructor]
        public BottomStripDockPane(TakDispatchRuntime runtime)
        {
            var view = new BottomStripView { DataContext = runtime.State };
            view.OpenPersonnelRequested += runtime.ShowPersonnelWindow;
            // Content is instantiated by WinTAK DockingManager via Content = typeof(BottomStripView),
            // and this DockPane serves as its DataContext.
            Runtime = runtime;
        }

        public TakDispatchRuntime Runtime { get; }
        public DispatcherStateService State => Runtime.State;
    }

    [Button("TakDispatch_RibbonStripBtn", "TAK CAD",
        ToolTip = "Открыть нижнюю ленту инцидентов TAK CAD",
        LargeImage = "pack://application:,,,/TakDispatch.WinTak;component/Assets/ic_tak_cad.png",
        SmallImage = "pack://application:,,,/TakDispatch.WinTak;component/Assets/ic_tak_cad_small.png")]
    public sealed class OpenDispatchStripButton : Button
    {
        private readonly IDockingManager _dockingManager;

        [ImportingConstructor]
        public OpenDispatchStripButton(IDockingManager dockingManager)
        {
            _dockingManager = dockingManager;
        }

        protected override void OnClick()
        {
            base.OnClick();
            var pane = _dockingManager.GetDockPane(BottomStripDockPane.ID);
            pane?.Activate();
        }
    }

    [Button("TakDispatch_RibbonPersonnelBtn", "Личный состав",
        ToolTip = "Открыть открепляемое окно личного состава (для 2-го монитора)",
        LargeImage = "pack://application:,,,/TakDispatch.WinTak;component/Assets/ic_tak_cad.png",
        SmallImage = "pack://application:,,,/TakDispatch.WinTak;component/Assets/ic_tak_cad_small.png")]
    public sealed class OpenPersonnelWindowButton : Button
    {
        private readonly TakDispatchRuntime _runtime;

        [ImportingConstructor]
        public OpenPersonnelWindowButton(TakDispatchRuntime runtime)
        {
            _runtime = runtime;
        }

        protected override void OnClick()
        {
            base.OnClick();
            _runtime.ShowPersonnelWindow();
        }
    }

    [Button("TakDispatch_RibbonBoardBtn", "Табло вызовов (ТВ)",
        ToolTip = "Открыть отдельную панель вызовов и архива для второго монитора / телевизора",
        LargeImage = "pack://application:,,,/TakDispatch.WinTak;component/Assets/ic_tak_cad.png",
        SmallImage = "pack://application:,,,/TakDispatch.WinTak;component/Assets/ic_tak_cad_small.png")]
    public sealed class OpenIncidentBoardButton : Button
    {
        private readonly TakDispatchRuntime _runtime;

        [ImportingConstructor]
        public OpenIncidentBoardButton(TakDispatchRuntime runtime)
        {
            _runtime = runtime;
        }

        protected override void OnClick()
        {
            base.OnClick();
            _runtime.ShowIncidentBoardWindow();
        }
    }

    [ModuleExport(typeof(TakDispatchModule), InitializationMode = InitializationMode.WhenAvailable)]
    public sealed class TakDispatchModule : IModule
    {
        private readonly TakDispatchRuntime _runtime;
        private readonly IDockingManager _dockingManager;

        [ImportingConstructor]
        public TakDispatchModule(TakDispatchRuntime runtime, IDockingManager dockingManager)
        {
            _runtime = runtime;
            _dockingManager = dockingManager;
        }

        public void Initialize()
        {
            _ = _runtime;
            Application.Current?.Dispatcher.BeginInvoke(
                DispatcherPriority.ApplicationIdle,
                new Action(() =>
                {
                    try
                    {
                        var pane = _dockingManager.GetDockPane(BottomStripDockPane.ID);
                        pane?.Activate();
                    }
                    catch
                    {
                        // Docking shell may not be ready yet; user can still open via Ribbon button.
                    }
                }));
        }
    }
}
