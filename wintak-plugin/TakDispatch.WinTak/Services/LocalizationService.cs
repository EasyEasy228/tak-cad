using System;
using System.ComponentModel;
using System.IO;

namespace TakDispatch.WinTak.Services
{
    public sealed class LocalizationService : INotifyPropertyChanged
    {
        public static LocalizationService Instance { get; } = new LocalizationService();

        private readonly string _settingsPath;
        private bool _isRussian = true;

        private LocalizationService()
        {
            var dir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
                "WinTAK",
                "TakCad");
            Directory.CreateDirectory(dir);
            _settingsPath = Path.Combine(dir, "lang.txt");
            try
            {
                if (File.Exists(_settingsPath))
                {
                    var saved = File.ReadAllText(_settingsPath).Trim().ToUpperInvariant();
                    _isRussian = saved != "EN";
                }
            }
            catch { }
        }

        public bool IsRussian
        {
            get => _isRussian;
            set
            {
                if (_isRussian == value) return;
                _isRussian = value;
                try { File.WriteAllText(_settingsPath, _isRussian ? "RU" : "EN"); } catch { }
                PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(string.Empty));
                LanguageChanged?.Invoke();
            }
        }

        public event Action? LanguageChanged;
        public event PropertyChangedEventHandler? PropertyChanged;

        public void ToggleLanguage() => IsRussian = !IsRussian;

        public string LangToggleLabel => _isRussian ? "RU / EN" : "EN / RU";
        public string AppTitle => "TAK CAD";
        public string FilterAll => _isRussian ? "ВСЕ" : "ALL";
        public string FilterUnverified => _isRussian ? "НА ПРОВЕРКЕ" : "UNVERIFIED";
        public string FilterUnassigned => _isRussian ? "ОЖИДАЮТ" : "UNASSIGNED";
        public string FilterAssigned => _isRussian ? "В РАБОТЕ" : "ASSIGNED";
        public string FilterSos => "SOS";
        public string FilterActive => _isRussian ? "АКТИВНЫЕ" : "ACTIVE";
        public string FilterArchive => _isRussian ? "АРХИВ" : "ARCHIVE";
        public string BtnCreateFromMap => _isRussian ? "+ С КАРТЫ" : "+ FROM MAP";
        public string BtnClickMapPrompt => _isRussian ? "КЛИК ПО КАРТЕ..." : "CLICK MAP...";
        public string BtnMerge => _isRussian ? "ОБЪЕДИНИТЬ" : "MERGE";
        public string BtnAar => "AAR";
        public string BtnWallboard => _isRussian ? "ТАБЛО (ТВ)" : "BOARD (TV)";
        public string BtnPersonnel => _isRussian ? "СОСТАВ" : "UNITS";
        public string BtnApprove => _isRussian ? "ПОДТВЕРДИТЬ" : "APPROVE";
        public string BtnReject => _isRussian ? "ОТКЛОНИТЬ" : "REJECT";
        public string BtnAssignPatrol => _isRussian ? "НАЗНАЧИТЬ" : "ASSIGN";
        public string BtnUnassign => _isRussian ? "СНЯТЬ" : "UNASSIGN";
        public string BtnAddNote => _isRussian ? "+ ЛОГ" : "+ NOTE";
        public string BtnClose => _isRussian ? "ЗАКРЫТЬ" : "CLOSE";
        public string BtnVideo => _isRussian ? "ВИДЕО БПЛА" : "UAS VIDEO";
        public string WallboardTitle => _isRussian ? "TAK CAD • ТАБЛО ВЫЗОВОВ" : "TAK CAD • INCIDENT BOARD";
        public string LiveReportsTitle => _isRussian ? "ЛЕНТА ДОКЛАДОВ (LIVE)" : "LIVE REPORTS FEED";
        public string PersonnelTitle => _isRussian ? "TAK CAD — ЛИЧНЫЙ СОСТАВ" : "TAK CAD — PERSONNEL";
        public string TopmostLabel => _isRussian ? "Поверх окон" : "Always on top";
        public string ColCallsign => _isRussian ? "Позывной" : "Callsign";
        public string ColStatus => _isRussian ? "Статус" : "Status";
        public string ColIncident => _isRussian ? "Вызов" : "Incident";
        public string ColDistance => _isRussian ? "Дистанция" : "Distance";
        public string ColEta => "ETA";
        public string ColBattery => _isRussian ? "АКБ" : "BAT";
        public string ColPing => _isRussian ? "Пинг" : "Ping";
        public string ColAction => _isRussian ? "Действие" : "Action";
        public string FullscreenEnter => _isRussian ? "ТВ / F11" : "TV / F11";
        public string FullscreenExit => _isRussian ? "ВЫЙТИ (ESC)" : "EXIT (ESC)";
        public string CreateTitle => _isRussian ? "НОВЫЙ ИНЦИДЕНТ С КАРТЫ" : "NEW INCIDENT FROM MAP";
        public string LabelCategory => _isRussian ? "КАТЕГОРИЯ" : "CATEGORY";
        public string LabelPriority => _isRussian ? "ПРИОРИТЕТ" : "PRIORITY";
        public string LabelNotes => _isRussian ? "ОПИСАНИЕ" : "DESCRIPTION";
        public string LabelAssignUnits => _isRussian ? "НАЗНАЧИТЬ ЭКИПАЖИ (ОПЦИОНАЛЬНО)" : "ASSIGN UNITS (OPTIONAL)";
        public string BtnCancel => _isRussian ? "ОТМЕНА" : "CANCEL";
        public string BtnCreate => _isRussian ? "СОЗДАТЬ ВЫЗОВ" : "CREATE CALL";
    }
}
