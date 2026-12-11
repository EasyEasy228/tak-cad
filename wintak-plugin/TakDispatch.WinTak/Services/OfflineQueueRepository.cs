using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;

namespace TakDispatch.WinTak.Services
{
    public sealed class QueuedCotItem
    {
        public string Id { get; set; } = Guid.NewGuid().ToString("N");
        public string CreatedUtc { get; set; } = DateTimeOffset.UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'");
        public string XmlPayload { get; set; } = string.Empty;
    }

    /// <summary>
    /// Durable local offline queue for outgoing WinTAK dispatcher CoT XML messages.
    /// Stores pending items chronologically under %AppData%\WinTAK\TakDispatch\offline_queue\
    /// and flushes them in order once transport recovers.
    /// </summary>
    public sealed class OfflineQueueRepository
    {
        private readonly object _sync = new object();
        private readonly string _queueDir;

        public OfflineQueueRepository(string? customDir = null)
        {
            _queueDir = customDir ?? Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
                "WinTAK",
                "TakDispatch",
                "offline_queue");
            Directory.CreateDirectory(_queueDir);
        }

        public void Enqueue(string xmlPayload)
        {
            if (string.IsNullOrWhiteSpace(xmlPayload)) return;
            lock (_sync)
            {
                var fileName = $"{DateTimeOffset.UtcNow:yyyyMMddHHmmssfff}_{Guid.NewGuid():N}.xml";
                File.WriteAllText(Path.Combine(_queueDir, fileName), xmlPayload, Encoding.UTF8);
            }
        }

        public List<KeyValuePair<string, string>> PeekChronological(int limit = 50)
        {
            lock (_sync)
            {
                if (!Directory.Exists(_queueDir)) return new List<KeyValuePair<string, string>>();
                return Directory.GetFiles(_queueDir, "*.xml")
                    .OrderBy(f => Path.GetFileName(f), StringComparer.Ordinal)
                    .Take(limit)
                    .Select(f => new KeyValuePair<string, string>(f, File.ReadAllText(f, Encoding.UTF8)))
                    .ToList();
            }
        }

        public void Remove(string filePath)
        {
            lock (_sync)
            {
                if (File.Exists(filePath))
                    File.Delete(filePath);
            }
        }
    }
}
