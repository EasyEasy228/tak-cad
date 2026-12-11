using System.Windows;
using System.Windows.Controls;
using TakDispatch.WinTak.Services;

namespace TakDispatch.WinTak.UI
{
    public partial class PersonnelWindow : Window
    {
        public PersonnelWindow(DispatcherStateService state)
        {
            InitializeComponent();
            DataContext = state;
        }

        private void OnTopmostChanged(object sender, RoutedEventArgs e)
        {
            Topmost = ChkTopmost.IsChecked == true;
        }

        private void OnAssignRowClick(object sender, RoutedEventArgs e)
        {
            if (DataContext is not DispatcherStateService state) return;
            if (sender is not Button btn || btn.Tag is not string unitUid) return;

            var selected = state.SelectedIncident;
            if (selected == null)
            {
                MessageBox.Show("Выберите инцидент в нижней ленте, чтобы назначить экипаж.", "TAK Dispatch", MessageBoxButton.OK, MessageBoxImage.Information);
                return;
            }
            state.AssignUnits(selected.Id, new[] { unitUid });
        }

        private void OnUnassignRowClick(object sender, RoutedEventArgs e)
        {
            if (DataContext is not DispatcherStateService state) return;
            if (sender is not Button btn || btn.Tag is not UnitRowVm row) return;
            var incId = row.Model.DispatchUnit.IncidentId;
            if (string.IsNullOrWhiteSpace(incId)) return;
            state.UnassignUnits(incId!, new[] { row.Uid });
        }
    }
}
