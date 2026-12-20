// FireTV Clean Launcher (Lumen Studio): Windows-Programm, das die Startseite gestaltet und per ADB auf den Fire TV uebertraegt.
// Wird mit dem in Windows enthaltenen Compiler gebaut (C# 5), siehe build.ps1.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using System.Windows.Threading;
using IOPath = System.IO.Path;

namespace LumenStudio
{
    public class Tile
    {
        public string id { get; set; }
        public string title { get; set; }
        public string mode { get; set; }   // original | image | color
        public string color { get; set; }
        public string image { get; set; }
    }

    public class Settings
    {
        public string ip { get; set; }
        public bool home { get; set; }
        public bool raphlex { get; set; }
        public bool appsOnly { get; set; }
        public bool noUpdateCheck { get; set; }
        public List<Tile> tiles { get; set; }
        public List<Tile> designs { get; set; }
        public string background { get; set; }   // null/original | image | color
        public string backgroundImage { get; set; }
        public string backgroundMotion { get; set; } // GIF oder MP4
        public string backgroundColor { get; set; }
        public bool backgroundBright { get; set; }
    }

    class AppInfo
    {
        public string Label;
        public string[] Packages;
        public string Color;
    }

    static class Catalog
    {
        public const string Settings = "settings";
        public const string Custom = "pkg:";

        public static readonly string[] Ids = { "youtube", "twitch", "disney", "netflix", "spotify", "prime", "raphlex", Settings };

        public static readonly Dictionary<string, AppInfo> Apps = new Dictionary<string, AppInfo>
        {
            { "youtube", Make("YouTube", "#B3261E", "com.amazon.firetv.youtube", "com.google.android.youtube.tv") },
            { "twitch", Make("Twitch", "#6441A5", "tv.twitch.android.viewer", "tv.twitch.android.app") },
            { "disney", Make("Disney+", "#11457E", "com.disney.disneyplus") },
            { "netflix", Make("Netflix", "#8C1018", "com.netflix.ninja", "com.netflix.mediaclient") },
            { "spotify", Make("Spotify", "#156B37", "com.spotify.tv.android", "com.spotify.music") },
            { "prime", Make("Prime Video", "#12587A", "com.amazon.firebat", "com.amazon.avod.thirdpartyclient", "com.amazon.amazonvideo.livingroom") },
            { "raphlex", Make("Raphlex", "#3B3F8F", "dev.raphuhn2000.raphlex") },
            { Settings, Make("Einstellungen", "#3A4152") }
        };

        static AppInfo Make(string label, string color, params string[] packages)
        {
            return new AppInfo { Label = label, Color = color, Packages = packages };
        }
    }

    class AdbException : Exception
    {
        public AdbException(string message) : base(message) { }
    }

    class Adb
    {
        readonly string exe;
        public string Device;

        public Adb(string exe) { this.exe = exe; }

        public void StartServer()
        {
            // Ohne Umleitung starten: der Hintergrunddienst wuerde sonst die Ausgabe offen halten.
            var info = new ProcessStartInfo(exe, "start-server") { UseShellExecute = false, CreateNoWindow = true };
            using (var process = Process.Start(info)) process.WaitForExit(30000);
        }

        public string Run(params string[] arguments)
        {
            return Execute(string.Join(" ", arguments.Select(Quote)));
        }

        public string Shell(string command)
        {
            return Run("-s", Device, "shell", command);
        }

        // Binaerdaten vom Geraet in eine Datei lesen.
        public void Download(string command, string target)
        {
            using (var process = Start("-s " + Quote(Device) + " exec-out " + Quote(command)))
            {
                var error = process.StandardError.ReadToEndAsync();
                using (var file = File.Create(target)) process.StandardOutput.BaseStream.CopyTo(file);
                Finish(process);
            }
        }

        static void Finish(Process process)
        {
            if (process.WaitForExit(180000)) return;
            process.Kill();
            throw new AdbException("Der Stick antwortet nicht.");
        }

        Process Start(string arguments)
        {
            return Process.Start(new ProcessStartInfo(exe, arguments)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            });
        }

        static string Quote(string value)
        {
            return value.IndexOfAny(new[] { ' ', '"', '&', ';', '(', ')' }) < 0 ? value : "\"" + value.Replace("\"", "\\\"") + "\"";
        }

        string Execute(string arguments)
        {
            var info = new ProcessStartInfo(exe, arguments)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                StandardOutputEncoding = Encoding.UTF8
            };
            using (var process = Process.Start(info))
            {
                var output = process.StandardOutput.ReadToEndAsync();
                var error = process.StandardError.ReadToEndAsync();
                if (!process.WaitForExit(180000))
                {
                    process.Kill();
                    throw new AdbException("Der Stick antwortet nicht.");
                }
                return (output.Result + error.Result).Trim();
            }
        }
    }

    class Studio
    {
        const string Package = "de.lumen.launcher";
        const string Service = "de.lumen.launcher/de.lumen.launcher.HomeService";
        const string Provider = "content://de.lumen.launcher.config";
        const string Raphlex = "dev.raphuhn2000.raphlex";
        const int ApkVersion = 21;
        static readonly string[] Palette = { "#3B3F8F", "#F2A65A", "#12587A", "#0F766E", "#156B37", "#8C1018", "#B3261E", "#9A5B00", "#6441A5", "#2A2F3B" };

        public Window Window;
        readonly string dataDir;
        readonly Adb adb;
        Settings settings;
        List<Tile> tiles = new List<Tile>();
        // Gestaltung auch von Kacheln merken, die gerade nicht auf der Startseite liegen.
        readonly Dictionary<string, Tile> designs = new Dictionary<string, Tile>();
        readonly Dictionary<string, string> installed = new Dictionary<string, string>(); // Paket -> Name
        readonly Dictionary<string, string> banners = new Dictionary<string, string>();   // Paket -> Datei
        Tile selected;
        bool AppsOnlyValue; // Stand des Hakens, auch aus Hintergrundaufgaben lesbar
        // Selbst installierte, startbare Apps: nur diese duerfen deinstalliert werden.
        readonly List<string> removable = new List<string>();
        bool updating;
        bool busy;
        bool loadedFromStick;
        string loadedIp;
        Point dragStart;
        Tile dragTile;
        bool dragging;
        bool compact;

        public Studio()
        {
            dataDir = IOPath.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "LumenStudio");
            Directory.CreateDirectory(IOPath.Combine(dataDir, "images"));
            string bin = IOPath.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "LumenStudio", "bin");
            Directory.CreateDirectory(bin);
            foreach (string name in new[] { "adb.exe", "AdbWinApi.dll", "AdbWinUsbApi.dll", "lumen.apk" }) Extract(name, IOPath.Combine(bin, name));
            adb = new Adb(IOPath.Combine(bin, "adb.exe"));
            ApkPath = IOPath.Combine(bin, "lumen.apk");

            using (var stream = Resource("Studio.xaml")) Window = (Window)XamlReader.Load(stream);
            LoadSettings();
            Wire();
            WireUpdate();
            LoadCachedApps();
            Refresh();
        }

        readonly string ApkPath;

        // ------------------------------------------------------------ Updates

        // Bei jedem Release erhoehen; muss zum Tag des Releases passen (v2.2 = "2.2").
        public const string AppVersion = "2.13";
        const string Repo = "RapHuhn2000/FireTV-Clean-Launcher";
        string updateApi = "https://api.github.com/repos/" + Repo + "/releases/latest";
        bool testUpdate;   // nur im Selbsttest: lokale Quelle und ohne Rueckfrage

        void WireUpdate()
        {
            Find<TextBlock>("VersionText").Text = "Version " + AppVersion + " · © 2026 RapHuhn2000";
            var box = Find<CheckBox>("UpdateCheck");
            box.IsChecked = !settings.noUpdateCheck;
            box.Click += delegate { settings.noUpdateCheck = box.IsChecked != true; SaveSettings(); };
            Find<TextBlock>("UpdateLink").MouseLeftButtonUp += async delegate { await CheckUpdate(true); };
        }

        // Beim Start: Reste der alten Version aufraeumen und, wenn gewuenscht, nach Updates sehen.
        public async Task StartupWork()
        {
            string old = Assembly.GetExecutingAssembly().Location + ".old";
            for (int i = 0; i < 10 && File.Exists(old); i++)
            {
                bool wait = false;
                try { File.Delete(old); } catch (IOException) { wait = true; } catch (UnauthorizedAccessException) { break; }
                if (wait) await Task.Delay(500);
            }
            if (!settings.noUpdateCheck) await CheckUpdate(false);
        }

        static bool Newer(string tag, out Version found)
        {
            Version current = new Version(AppVersion);
            return Version.TryParse((tag ?? "").TrimStart('v', 'V'), out found) && found > current;
        }

        async Task CheckUpdate(bool manual)
        {
            string tag = null, exeUrl = null, sumsUrl = null;
            Version latest = null;
            bool newer = false;
            try
            {
                await Task.Run(() =>
                {
                    ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
                    string json;
                    using (var client = new WebClient())
                    {
                        client.Headers.Add("User-Agent", "LumenStudio/" + AppVersion);
                        json = client.DownloadString(updateApi);
                    }
                    var release = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(json);
                    tag = release.ContainsKey("tag_name") ? release["tag_name"] as string : null;
                    newer = Newer(tag, out latest);
                    var assets = release.ContainsKey("assets") ? release["assets"] as System.Collections.ArrayList : null;
                    if (assets == null) return;
                    foreach (Dictionary<string, object> asset in assets)
                    {
                        string name = (string)asset["name"], url = (string)asset["browser_download_url"];
                        if (name == "LumenStudio.exe") exeUrl = url;
                        if (name == "SHA256SUMS.txt") sumsUrl = url;
                    }
                });
            }
            catch (Exception)
            {
                if (manual) Say("⚠ Die Update-Suche ist fehlgeschlagen. Ist der PC online?");
                return;
            }
            if (!newer)
            {
                if (manual) Say("✓ Du hast die neueste Version (" + AppVersion + ").");
                return;
            }
            if (exeUrl == null || sumsUrl == null || !(testUpdate || (exeUrl.StartsWith("https://github.com/" + Repo + "/") && sumsUrl.StartsWith("https://github.com/" + Repo + "/"))))
            {
                if (manual) Say("⚠ Version " + latest + " ist da, lässt sich aber nicht automatisch laden. Bitte auf GitHub herunterladen.");
                return;
            }
            if (!testUpdate && !Confirm("Version " + latest + " ist verfügbar (du hast " + AppVersion + ").\n\nJetzt aktualisieren? Das Programm startet danach neu.")) return;
            await ApplyUpdate(exeUrl, sumsUrl, latest.ToString());
        }

        async Task ApplyUpdate(string exeUrl, string sumsUrl, string version)
        {
            string self = Assembly.GetExecutingAssembly().Location;
            string folder = IOPath.Combine(dataDir, "update");
            string download = IOPath.Combine(folder, "LumenStudio.exe");
            try
            {
                Say("Lade Version " + version + " …");
                await Task.Run(() =>
                {
                    Directory.CreateDirectory(folder);
                    string sums;
                    using (var client = new WebClient())
                    {
                        client.Headers.Add("User-Agent", "LumenStudio/" + AppVersion);
                        sums = client.DownloadString(sumsUrl);
                        client.Headers.Add("User-Agent", "LumenStudio/" + AppVersion);
                        client.DownloadFile(exeUrl, download);
                    }
                    // Die Pruefsumme muss zur heruntergeladenen Datei passen, sonst wird nichts ersetzt.
                    string hash;
                    using (var sha = SHA256.Create())
                    using (var stream = File.OpenRead(download))
                        hash = BitConverter.ToString(sha.ComputeHash(stream)).Replace("-", "").ToLowerInvariant();
                    var line = sums.Split('\n').FirstOrDefault(l => l.Contains("LumenStudio.exe"));
                    if (line == null || !line.Trim().ToLowerInvariant().StartsWith(hash))
                        throw new AdbException("Die Prüfsumme der Datei stimmt nicht. Das Update wurde nicht eingespielt.");
                });
                // Eine laufende EXE laesst sich umbenennen, aber nicht ueberschreiben.
                string old = self + ".old";
                if (File.Exists(old)) File.Delete(old);
                File.Move(self, old);
                try { File.Move(download, self); }
                catch (Exception) { File.Move(old, self); throw; }
            }
            catch (UnauthorizedAccessException)
            {
                Say("⚠ In diesem Ordner darf das Programm sich nicht ersetzen. Bitte die neue Version von GitHub laden.");
                return;
            }
            catch (Exception e)
            {
                Say("⚠ Update fehlgeschlagen: " + e.Message);
                return;
            }
            Process.Start(self);
            Window.Close();
        }

        // Namen und Bilder vom letzten Verbinden zeigen, solange noch nicht verbunden ist.
        void LoadCachedApps()
        {
            string cache = IOPath.Combine(dataDir, "stick");
            string file = IOPath.Combine(cache, "state.json");
            if (!File.Exists(file)) return;
            try { ReadApps(new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(File.ReadAllText(file, Encoding.UTF8)), cache, ""); }
            catch (Exception) { installed.Clear(); banners.Clear(); } // Beschaedigter Zwischenspeicher: erst beim Verbinden neu lesen.
        }

        static Stream Resource(string name)
        {
            return Assembly.GetExecutingAssembly().GetManifestResourceStream(name);
        }

        static void Extract(string name, string target)
        {
            try
            {
                using (var source = Resource(name))
                using (var file = File.Create(target)) source.CopyTo(file);
            }
            catch (IOException)
            {
                // Laeuft schon (ADB-Dienst haelt die Datei offen): vorhandene Fassung nutzen.
                if (!File.Exists(target)) throw;
            }
        }

        T Find<T>(string name) where T : class
        {
            return Window.FindName(name) as T;
        }

        // ------------------------------------------------------------ Speichern

        void LoadSettings()
        {
            string file = IOPath.Combine(dataDir, "design.json");
            if (File.Exists(file))
            {
                try { settings = new JavaScriptSerializer().Deserialize<Settings>(File.ReadAllText(file)); }
                catch (ArgumentException) { settings = null; }
                catch (InvalidOperationException) { settings = null; }
            }
            if (settings == null) settings = new Settings { ip = "", home = true };
            foreach (var tile in settings.designs ?? new List<Tile>()) designs[tile.id] = tile;
            tiles = settings.tiles != null && settings.tiles.Count > 0 ? settings.tiles : Catalog.Ids.Select(NewTile).ToList();
            Find<TextBox>("IpBox").Text = settings.ip ?? "";
            Find<CheckBox>("HomeCheck").IsChecked = settings.home;
            Find<CheckBox>("RaphlexCheck").IsChecked = settings.raphlex;
            Find<CheckBox>("AppsOnlyCheck").IsChecked = settings.appsOnly;
        }

        public void SaveSettings()
        {
            settings.ip = Find<TextBox>("IpBox").Text.Trim();
            settings.home = Find<CheckBox>("HomeCheck").IsChecked == true;
            settings.raphlex = Find<CheckBox>("RaphlexCheck").IsChecked == true;
            settings.appsOnly = AppsOnly;
            settings.tiles = tiles;
            foreach (var tile in tiles) designs[tile.id] = tile;
            settings.designs = designs.Values.ToList();
            File.WriteAllText(IOPath.Combine(dataDir, "design.json"), new JavaScriptSerializer().Serialize(settings));
        }

        Tile NewTile(string id)
        {
            Tile known;
            if (designs.TryGetValue(id, out known)) return known;
            AppInfo app;
            return new Tile { id = id, mode = "original", color = Catalog.Apps.TryGetValue(id, out app) ? app.Color : "#2A2F3B" };
        }

        // ------------------------------------------------------------ Namen und Bilder

        string DefaultName(string id)
        {
            AppInfo app;
            if (Catalog.Apps.TryGetValue(id, out app)) return app.Label;
            string package = id.Substring(Catalog.Custom.Length), label;
            return installed.TryGetValue(package, out label) ? label : package;
        }

        string Name(Tile tile)
        {
            return string.IsNullOrWhiteSpace(tile.title) ? DefaultName(tile.id) : tile.title;
        }

        string InstalledPackage(string id)
        {
            AppInfo app;
            string[] candidates = Catalog.Apps.TryGetValue(id, out app) ? app.Packages : new[] { id.Substring(Catalog.Custom.Length) };
            return candidates.FirstOrDefault(installed.ContainsKey);
        }

        static BitmapImage LoadImage(string path)
        {
            if (path == null || !File.Exists(path)) return null;
            try
            {
                var image = new BitmapImage();
                image.BeginInit();
                image.CacheOption = BitmapCacheOption.OnLoad;
                image.CreateOptions = BitmapCreateOptions.IgnoreImageCache;
                image.UriSource = new Uri(path);
                image.EndInit();
                image.Freeze();
                return image;
            }
            catch (NotSupportedException) { return null; }
            catch (IOException) { return null; }
        }

        static Brush Hex(string value)
        {
            return new SolidColorBrush((Color)ColorConverter.ConvertFromString(value));
        }

        static Brush Gradient(string value)
        {
            return new LinearGradientBrush((Color)ColorConverter.ConvertFromString(value), Color.FromRgb(0x15, 0x18, 0x21), new Point(0, 0), new Point(1, 1));
        }

        static TextBlock Text(string value, double size, Brush brush)
        {
            return new TextBlock
            {
                Text = value, FontSize = size, Foreground = brush, FontWeight = FontWeights.SemiBold,
                TextAlignment = TextAlignment.Center, TextWrapping = TextWrapping.Wrap,
                HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(10, 0, 10, 0)
            };
        }

        // Inhalt einer Kachel in 196 x 110 Punkten, wie auf dem Fernseher.
        FrameworkElement Face(Tile tile)
        {
            var grid = new Grid { Width = 196, Height = 110 };
            BitmapImage picture = null;
            if (tile.mode == "image") picture = LoadImage(tile.image);
            string package = tile.id == Catalog.Settings ? null : InstalledPackage(tile.id);
            string banner;
            if (picture == null && tile.mode == "original" && package != null && banners.TryGetValue(package, out banner)) picture = LoadImage(banner);

            if (picture != null)
            {
                grid.Background = new ImageBrush(picture) { Stretch = Stretch.UniformToFill };
            }
            else
            {
                bool missing = loadedFromStick && tile.id != Catalog.Settings && package == null && tile.mode == "original";
                grid.Background = Gradient(missing ? "#22262F" : tile.color);
                string label = tile.id == Catalog.Settings && tile.mode != "color" ? "☰  " + Name(tile) : Name(tile);
                if (missing) label += "\nNicht installiert";
                grid.Children.Add(Text(label, missing ? 15 : 20, missing ? Hex("#B8ABC4") : Brushes.White));
            }
            return grid;
        }

        // ------------------------------------------------------------ Hintergrund waehlen

        string shownBackground;

        bool CustomBackground()
        {
            return settings.background == "color" || (settings.background == "image" && LoadImage(settings.backgroundImage) != null);
        }

        const long MotionLimit = 30 * 1024 * 1024;

        bool MotionBackground()
        {
            return settings.background == "motion" && File.Exists(settings.backgroundMotion ?? "");
        }

        // Vorschau: erstes Bild des GIFs; bei Videos ein Platzhalter.
        BitmapSource DrawMotionPreview()
        {
            var visual = new DrawingVisual();
            using (var dc = visual.RenderOpen())
            {
                var screen = new Rect(0, 0, 1920, 1080);
                var picture = settings.backgroundMotion.EndsWith(".gif", StringComparison.OrdinalIgnoreCase) ? LoadImage(settings.backgroundMotion) : null;
                if (picture != null)
                {
                    double scale = Math.Max(1920.0 / picture.PixelWidth, 1080.0 / picture.PixelHeight);
                    double width = picture.PixelWidth * scale, height = picture.PixelHeight * scale;
                    dc.PushClip(new RectangleGeometry(screen));
                    dc.DrawImage(picture, new Rect((1920 - width) / 2, (1080 - height) / 2, width, height));
                    if (!settings.backgroundBright) dc.DrawRectangle(new SolidColorBrush(Color.FromArgb(0x80, 0, 0, 0)), null, screen);
                    dc.Pop();
                }
                else
                {
                    dc.DrawRectangle(new LinearGradientBrush(Color.FromRgb(0x1B, 0x15, 0x3A), Color.FromRgb(0x05, 0x06, 0x0C), new Point(0, 0), new Point(1, 1)), null, screen);
                    var text = new FormattedText("\u25B6 Video-Hintergrund (läuft auf dem Fernseher)", CultureInfo.CurrentUICulture, FlowDirection.LeftToRight,
                        new Typeface("Segoe UI"), 44, new SolidColorBrush(Color.FromArgb(0x99, 0xEF, 0xF3, 0xFF)));
                    dc.DrawText(text, new Point((1920 - text.Width) / 2, 940));
                }
            }
            var bitmap = new RenderTargetBitmap(1920, 1080, 96, 96, PixelFormats.Pbgra32);
            bitmap.Render(visual);
            return bitmap;
        }

        void ShowBackground()
        {
            bool image = settings.background == "image" || settings.background == "motion";
            Find<CheckBox>("DimCheck").IsEnabled = image;
            Find<CheckBox>("DimCheck").IsChecked = !settings.backgroundBright;
            string key = settings.background + "|" + settings.backgroundImage + "|" + settings.backgroundColor + "|" + settings.backgroundBright + "|" + settings.backgroundMotion;
            if (key == shownBackground) return;
            shownBackground = key;
            Find<Image>("Backdrop").Source = MotionBackground() ? DrawMotionPreview() : CustomBackground() ? DrawCustomBackground() : DrawBackdrop();
        }

        // 1920 x 1080, so wie es auf den Stick geht.
        BitmapSource DrawCustomBackground()
        {
            var visual = new DrawingVisual();
            using (var dc = visual.RenderOpen())
            {
                var screen = new Rect(0, 0, 1920, 1080);
                if (settings.background == "color")
                {
                    var color = (Color)ColorConverter.ConvertFromString(settings.backgroundColor);
                    dc.DrawRectangle(new LinearGradientBrush(color, Color.FromRgb(0x05, 0x06, 0x0C), new Point(0, 0), new Point(1, 1)), null, screen);
                }
                else
                {
                    var picture = LoadImage(settings.backgroundImage);
                    double scale = Math.Max(1920.0 / picture.PixelWidth, 1080.0 / picture.PixelHeight);
                    double width = picture.PixelWidth * scale, height = picture.PixelHeight * scale;
                    dc.PushClip(new RectangleGeometry(screen));
                    dc.DrawImage(picture, new Rect((1920 - width) / 2, (1080 - height) / 2, width, height));
                    if (!settings.backgroundBright) dc.DrawRectangle(new SolidColorBrush(Color.FromArgb(0x80, 0, 0, 0)), null, screen);
                    dc.Pop();
                }
            }
            var bitmap = new RenderTargetBitmap(1920, 1080, 96, 96, PixelFormats.Pbgra32);
            bitmap.Render(visual);
            return bitmap;
        }

        void WireBackground()
        {
            var swatches = Find<WrapPanel>("BackgroundSwatches");
            foreach (string value in Palette)
            {
                string color = value;
                var dot = new Ellipse { Width = 22, Height = 22, Fill = Hex(color), Stroke = Hex("#55E8C9B0"), Margin = new Thickness(0, 0, 7, 8), Cursor = Cursors.Hand };
                dot.MouseLeftButtonUp += delegate { settings.background = "color"; settings.backgroundColor = color; ShowBackground(); };
                swatches.Children.Add(dot);
            }
            Find<Button>("BackgroundOriginalButton").Click += delegate { settings.background = "original"; ShowBackground(); };
            Find<Button>("BackgroundImageButton").Click += delegate
            {
                var dialog = new Microsoft.Win32.OpenFileDialog { Filter = "Bilder|*.png;*.jpg;*.jpeg;*.bmp", Title = "Hintergrundbild wählen" };
                if (dialog.ShowDialog(Window) != true) return;
                string copy = IOPath.Combine(dataDir, "images", "bg-" + Guid.NewGuid().ToString("N") + IOPath.GetExtension(dialog.FileName));
                File.Copy(dialog.FileName, copy);
                if (LoadImage(copy) == null) { Say("⚠ Dieses Bild kann nicht gelesen werden."); return; }
                settings.background = "image";
                settings.backgroundImage = copy;
                settings.backgroundBright = false;
                ShowBackground();
            };
            Find<Button>("BackgroundMotionButton").Click += delegate
            {
                var dialog = new Microsoft.Win32.OpenFileDialog { Filter = "Animationen|*.gif;*.mp4", Title = "GIF oder Video wählen" };
                if (dialog.ShowDialog(Window) != true) return;
                if (new FileInfo(dialog.FileName).Length > MotionLimit) { Say("⚠ Die Datei ist größer als 30 MB und würde ruckeln. Bitte eine kleinere wählen."); return; }
                string copy = IOPath.Combine(dataDir, "images", "motion-" + Guid.NewGuid().ToString("N") + IOPath.GetExtension(dialog.FileName).ToLowerInvariant());
                File.Copy(dialog.FileName, copy);
                settings.background = "motion";
                settings.backgroundMotion = copy;
                settings.backgroundBright = false;
                ShowBackground();
            };
            Find<CheckBox>("DimCheck").Click += delegate
            {
                settings.backgroundBright = Find<CheckBox>("DimCheck").IsChecked != true;
                ShowBackground();
            };
        }

        // ------------------------------------------------------------ Anzeige

        // ------------------------------------------------------------ Layout als Vorlage
        // ZIP mit layout.json und allen Bildern, gleiches Format wie in der Handy-App.
        // Enthaelt Kacheln, Reihenfolge, Namen, Bilder und Hintergrund; nicht die IP-Adresse oder Schalter.

        const string LayoutFormat = "firetv-clean-launcher-layout";
        const long LayoutMaxTotal = 200L * 1024 * 1024;
        const long LayoutMaxJson = 2L * 1024 * 1024;

        static string LayoutImageExtension(string name)
        {
            string n = name.ToLowerInvariant();
            foreach (string ext in new[] { ".png", ".jpg", ".gif", ".webp", ".mp4" }) if (n.EndsWith(ext)) return ext;
            return n.EndsWith(".jpeg") ? ".jpg" : null;
        }

        Dictionary<string, object> LayoutTile(Dictionary<string, string> names, Tile t)
        {
            var o = new Dictionary<string, object>();
            o["id"] = t.id; o["mode"] = t.mode ?? "original"; o["color"] = t.color;
            if (t.title != null) o["title"] = t.title;
            string entry = LayoutEntry(names, t.image);
            if (entry != null) o["image"] = entry;
            else if (t.mode == "image") o["mode"] = "original";
            return o;
        }

        static string LayoutEntry(Dictionary<string, string> names, string path)
        {
            if (string.IsNullOrEmpty(path) || !File.Exists(path)) return null;
            string known;
            if (!names.TryGetValue(path, out known))
            {
                known = "images/" + names.Count + "-" + IOPath.GetFileName(path);
                names[path] = known;
            }
            return known;
        }

        void SaveLayout(string file)
        {
            SaveSettings();
            var names = new Dictionary<string, string>();
            var o = new Dictionary<string, object>();
            o["format"] = LayoutFormat; o["version"] = 1;
            string background = settings.background ?? "original";
            string bgImage = LayoutEntry(names, settings.backgroundImage), bgMotion = LayoutEntry(names, settings.backgroundMotion);
            if (background == "image" && bgImage == null) background = "original";
            if (background == "motion" && bgMotion == null) background = "original";
            o["background"] = background;
            o["backgroundColor"] = settings.backgroundColor ?? "#1B1F2A";
            o["backgroundBright"] = settings.backgroundBright;
            if (bgImage != null) o["backgroundImage"] = bgImage;
            if (bgMotion != null) o["backgroundMotion"] = bgMotion;
            o["tiles"] = tiles.Select(t => (object)LayoutTile(names, t)).ToList();
            o["designs"] = designs.Values.Select(t => (object)LayoutTile(names, t)).ToList();
            string temp = file + ".tmp";
            using (var stream = File.Create(temp))
            using (var zip = new System.IO.Compression.ZipArchive(stream, System.IO.Compression.ZipArchiveMode.Create))
            {
                var json = zip.CreateEntry("layout.json");
                using (var w = new StreamWriter(json.Open(), new UTF8Encoding(false))) w.Write(new JavaScriptSerializer().Serialize(o));
                foreach (var pair in names)
                {
                    var e = zip.CreateEntry(pair.Value, System.IO.Compression.CompressionLevel.Optimal);
                    using (var target = e.Open()) using (var source = File.OpenRead(pair.Key)) source.CopyTo(target);
                }
            }
            if (File.Exists(file)) File.Delete(file);
            File.Move(temp, file);
        }

        static string Str(Dictionary<string, object> o, string key)
        {
            object v;
            return o.TryGetValue(key, out v) && v != null ? Convert.ToString(v, CultureInfo.InvariantCulture) : null;
        }

        Tile LayoutRestore(Dictionary<string, object> o, Dictionary<string, string> files)
        {
            string id = Str(o, "id");
            if (string.IsNullOrEmpty(id)) throw new InvalidDataException("Eine Kachel hat keine Kennung.");
            var t = new Tile { id = id, title = Str(o, "title"), mode = Str(o, "mode") ?? "original", color = Str(o, "color") };
            AppInfo app;
            if (t.color == null) t.color = Catalog.Apps.TryGetValue(id, out app) ? app.Color : "#2A2F3B";
            string image = Str(o, "image");
            if (image != null)
            {
                string local;
                t.image = files.TryGetValue(image, out local) ? local : null;
                if (t.image == null && t.mode == "image") t.mode = "original";
            }
            return t;
        }

        void LoadLayout(string file)
        {
            Dictionary<string, object> o = null;
            var files = new Dictionary<string, string>();
            var created = new List<string>();
            long total = 0;
            try
            {
                using (var zip = new System.IO.Compression.ZipArchive(File.OpenRead(file), System.IO.Compression.ZipArchiveMode.Read))
                {
                    foreach (var e in zip.Entries)
                    {
                        if (e.FullName.EndsWith("/")) continue;
                        total += e.Length;
                        if (total > LayoutMaxTotal) throw new InvalidDataException("Die Vorlage ist zu groß.");
                        if (e.FullName == "layout.json")
                        {
                            if (e.Length > LayoutMaxJson) throw new InvalidDataException("Die Datei ist keine gültige Vorlage.");
                            using (var r = new StreamReader(e.Open(), Encoding.UTF8))
                                o = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(r.ReadToEnd());
                        }
                        else if (e.FullName.StartsWith("images/"))
                        {
                            string ext = LayoutImageExtension(e.FullName);
                            if (ext == null) continue;
                            // Der Name im ZIP wird nie als Pfad benutzt: so kann kein Eintrag woanders landen.
                            string target = IOPath.Combine(dataDir, "images", Guid.NewGuid().ToString("N") + ext);
                            created.Add(target);
                            using (var from = e.Open()) using (var to = File.Create(target)) from.CopyTo(to);
                            files[e.FullName] = target;
                        }
                    }
                }
                if (o == null || Str(o, "format") != LayoutFormat || !(o.ContainsKey("tiles") && o["tiles"] is System.Collections.IList))
                    throw new InvalidDataException("Das ist keine Layout-Vorlage von FireTV Clean Launcher.");
                var newTiles = new List<Tile>();
                foreach (var item in (System.Collections.IList)o["tiles"])
                {
                    var d = item as Dictionary<string, object>;
                    if (d == null) throw new InvalidDataException("Die Datei ist keine gültige Vorlage.");
                    newTiles.Add(LayoutRestore(d, files));
                }
                if (newTiles.Count == 0) throw new InvalidDataException("Die Vorlage enthält keine Kacheln.");
                var newDesigns = new List<Tile>();
                if (o.ContainsKey("designs") && o["designs"] is System.Collections.IList)
                    foreach (var item in (System.Collections.IList)o["designs"])
                    {
                        var d = item as Dictionary<string, object>;
                        if (d != null) newDesigns.Add(LayoutRestore(d, files));
                    }
                string background = Str(o, "background") ?? "original";
                string image, motion;
                files.TryGetValue(Str(o, "backgroundImage") ?? "", out image);
                files.TryGetValue(Str(o, "backgroundMotion") ?? "", out motion);
                if (background == "image" && image == null) background = "original";
                if (background == "motion" && motion == null) background = "original";
                tiles = newTiles;
                designs.Clear();
                foreach (var t in newDesigns) designs[t.id] = t;
                settings.background = background;
                settings.backgroundImage = image;
                settings.backgroundMotion = motion;
                settings.backgroundColor = Str(o, "backgroundColor") ?? "#1B1F2A";
                settings.backgroundBright = Str(o, "backgroundBright") == "True";
                created.Clear();
            }
            finally
            {
                foreach (string f in created) { try { File.Delete(f); } catch (IOException) { } }
            }
            selected = tiles[0];
            SaveSettings();
            Refresh();
        }

        void ChooseLayoutAction(Button anchor)
        {
            var menu = new ContextMenu { PlacementTarget = anchor, Placement = PlacementMode.Top };
            var save = new MenuItem { Header = "Layout speichern…" };
            var load = new MenuItem { Header = "Layout laden…" };
            save.Click += delegate
            {
                var dialog = new Microsoft.Win32.SaveFileDialog { Filter = "Layout-Vorlage|*.zip", FileName = "FireTV-Clean-Launcher-Layout.zip", Title = "Layout speichern" };
                if (dialog.ShowDialog(Window) != true) return;
                try { SaveLayout(dialog.FileName); Say("✓ Layout gespeichert. Mit „Layout als Vorlage… → Layout laden“ kannst du es hier oder in der Handy-App wieder öffnen."); }
                catch (Exception e) { Say("⚠ Speichern nicht möglich: " + e.Message); }
            };
            load.Click += delegate
            {
                var dialog = new Microsoft.Win32.OpenFileDialog { Filter = "Layout-Vorlage|*.zip", Title = "Layout laden" };
                if (dialog.ShowDialog(Window) != true) return;
                if (!Confirm("Layout laden?\n\nDeine aktuellen Kacheln und der Hintergrund werden durch die Vorlage ersetzt. Die IP-Adresse und die Schalter bleiben.")) return;
                try { LoadLayout(dialog.FileName); Say("✓ Layout geladen. Es liegt noch nicht auf dem Stick: tippe auf „Auf den Stick übertragen“."); }
                catch (InvalidDataException e) { Say("⚠ " + e.Message); }
                catch (IOException e) { Say("⚠ Die Datei kann nicht gelesen werden: " + e.Message); }
                catch (ArgumentException e) { Say("⚠ Die Datei ist keine gültige Vorlage."); }
                catch (InvalidOperationException e) { Say("⚠ Die Datei ist keine gültige Vorlage."); }
            };
            menu.Items.Add(save);
            menu.Items.Add(load);
            menu.IsOpen = true;
        }

        void Refresh()
        {
            var grid = Find<UniformGrid>("TileGrid");
            grid.Children.Clear();
            if (selected == null || !tiles.Contains(selected)) selected = tiles[0];
            // Wie auf dem Stick: ab der dritten Reihe kleinere Kacheln.
            compact = tiles.Count > 8;
            grid.Width = compact ? 736 : 864;
            foreach (var tile in tiles) grid.Children.Add(Card(tile));
            RefreshEditor();
            RefreshApps();
            ShowBackground();
            Find<TextBlock>("ClockText").Text = DateTime.Now.ToString("HH:mm", CultureInfo.InvariantCulture);
        }

        FrameworkElement Card(Tile tile)
        {
            bool active = tile == selected;
            var face = Face(tile);
            face.Clip = new RectangleGeometry(new Rect(0, 0, 196, 110), 14, 14);
            var ring = new Border
            {
                CornerRadius = new CornerRadius(17), BorderThickness = new Thickness(4),
                BorderBrush = active ? Hex("#F2A65A") : Brushes.Transparent,
                Child = compact ? (UIElement)new Viewbox { Width = 164, Height = 92, Child = face } : face,
                HorizontalAlignment = HorizontalAlignment.Center
            };
            var panel = new StackPanel { Margin = new Thickness(6, compact ? 2 : 6, 6, compact ? 2 : 6), Background = Brushes.Transparent, Cursor = Cursors.Hand };
            panel.Children.Add(ring);
            var caption = Text(Name(tile), 14, active ? Brushes.White : Hex("#B8ABC4"));
            caption.Margin = new Thickness(0, compact ? 2 : 6, 0, 0);
            caption.TextWrapping = TextWrapping.NoWrap;
            panel.Children.Add(caption);
            if (dragging && tile == dragTile)
            {
                // Die gezogene Kachel hebt sich ab.
                panel.Opacity = 0.75;
                panel.RenderTransformOrigin = new Point(0.5, 0.5);
                panel.RenderTransform = new ScaleTransform(1.1, 1.1);
                panel.Cursor = Cursors.SizeAll;
            }
            return panel;
        }

        // ------------------------------------------------------------ Verschieben mit der Maus

        // Feld im Raster unter dem Mauszeiger.
        int CellIndex(UniformGrid grid, Point at)
        {
            int rows = (tiles.Count + 3) / 4;
            int column = Math.Max(0, Math.Min(3, (int)(at.X / (grid.ActualWidth / 4))));
            int row = Math.Max(0, Math.Min(rows - 1, (int)(at.Y / (grid.ActualHeight / rows))));
            return row * 4 + column;
        }

        void WireDrag()
        {
            var grid = Find<UniformGrid>("TileGrid");
            grid.MouseLeftButtonDown += delegate(object s, MouseButtonEventArgs e)
            {
                ApplyTitle();
                int index = CellIndex(grid, e.GetPosition(grid));
                if (index >= tiles.Count) return;
                dragTile = tiles[index];
                selected = dragTile;
                dragStart = e.GetPosition(grid);
                grid.CaptureMouse();
                Refresh();
            };
            grid.MouseMove += delegate(object s, MouseEventArgs e)
            {
                if (dragTile == null || e.LeftButton != MouseButtonState.Pressed) return;
                Point at = e.GetPosition(grid);
                if (!dragging && (at - dragStart).Length < 8) return;
                bool started = !dragging;
                dragging = true;
                // Die anderen Kacheln ruecken schon beim Ziehen zur Seite.
                int target = Math.Min(tiles.Count - 1, CellIndex(grid, at));
                if (tiles.IndexOf(dragTile) != target)
                {
                    tiles.Remove(dragTile);
                    tiles.Insert(target, dragTile);
                    Refresh();
                }
                else if (started) Refresh();
            };
            grid.MouseLeftButtonUp += delegate { EndDrag(); };
            grid.LostMouseCapture += delegate { EndDrag(); };
        }

        void EndDrag()
        {
            if (dragTile == null) return;
            dragTile = null;
            dragging = false;
            Find<UniformGrid>("TileGrid").ReleaseMouseCapture();
            Refresh();
        }

        void RefreshEditor()
        {
            updating = true;
            Find<TextBox>("TitleBox").Text = Name(selected);
            Find<RadioButton>("ModeOriginal").IsChecked = selected.mode == "original";
            Find<RadioButton>("ModeImage").IsChecked = selected.mode == "image";
            Find<RadioButton>("ModeColor").IsChecked = selected.mode == "color";
            Find<RadioButton>("ModeOriginal").Content = selected.id == Catalog.Settings ? "Standard-Symbol" : "Originalbild der App";
            Find<Button>("RemoveButton").IsEnabled = !busy && selected.id != Catalog.Settings;
            updating = false;
        }

        void RefreshApps()
        {
            var list = Find<ListBox>("AppList");
            list.Items.Clear();
            var available = Available();
            foreach (string id in available)
                list.Items.Add(new ListBoxItem { Content = DefaultName(id), Tag = id, Padding = new Thickness(8, 5, 8, 5), Foreground = Hex("#F5EFE8") });
            if (available.Count == 0)
                list.Items.Add(new ListBoxItem { Content = loadedFromStick ? "Alle Apps liegen schon drauf." : "Erst verbinden, dann erscheinen deine Apps.", IsEnabled = false });
        }

        // Apps, die noch nicht auf der Startseite liegen.
        List<string> Available()
        {
            var covered = new HashSet<string>(Catalog.Apps.Values.SelectMany(a => a.Packages));
            var available = new List<string>(Catalog.Ids.Where(id => tiles.All(t => t.id != id)));
            available.AddRange(installed.Where(p => !covered.Contains(p.Key)).OrderBy(p => p.Value)
                .Select(p => Catalog.Custom + p.Key).Where(id => tiles.All(t => t.id != id)));
            return available;
        }

        void AddTile(string id)
        {
            selected = NewTile(id);
            tiles.Add(selected);
            Refresh();
        }

        void ShowAddMenu()
        {
            var menu = new ContextMenu { MaxHeight = 420, PlacementTarget = Find<Button>("PlusButton"), Placement = PlacementMode.Bottom };
            foreach (string value in Available())
            {
                string id = value;
                var item = new MenuItem { Header = DefaultName(id) };
                item.Click += delegate { AddTile(id); };
                menu.Items.Add(item);
            }
            if (!loadedFromStick)
                menu.Items.Add(new MenuItem { Header = "Erst verbinden, dann erscheinen alle deine Apps.", IsEnabled = false });
            menu.IsOpen = true;
        }

        bool AppsOnly { get { return Find<CheckBox>("AppsOnlyCheck").IsChecked == true; } }

        // Im Modus "Nur Apps verwalten" ist alles zur Startseite ausgeschaltet.
        void ShowMode()
        {
            bool design = !AppsOnly;
            foreach (string name in new[] { "PreviewPanel", "EditorPanel" })
            {
                var part = Find<FrameworkElement>(name);
                part.IsEnabled = design;
                part.Opacity = design ? 1 : 0.3;
            }
            Find<CheckBox>("HomeCheck").IsEnabled = design;
            Find<CheckBox>("RaphlexCheck").IsEnabled = design;
            Find<Button>("SendButton").IsEnabled = design && !busy;
        }

        // Ohne Lumen auf dem Stick: startbare Apps direkt ueber ADB erfragen.
        Dictionary<string, object> PlainState()
        {
            var names = new Dictionary<string, string>();
            foreach (var app in Catalog.Apps.Values)
                foreach (string package in app.Packages) names[package] = app.Label;
            for (int i = 0; i < StoreApps.GetLength(0); i++) names[StoreApps[i, 1]] = StoreApps[i, 0];
            var found = new HashSet<string>();
            foreach (string category in new[] { "LEANBACK_LAUNCHER", "LAUNCHER" })
                foreach (Match match in Regex.Matches(adb.Shell("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category." + category), @"^\s*([A-Za-z0-9_.]+)/", RegexOptions.Multiline))
                    found.Add(match.Groups[1].Value);
            var apps = new System.Collections.ArrayList();
            foreach (string package in found)
            {
                string label;
                apps.Add(new Dictionary<string, object> { { "package", package }, { "label", names.TryGetValue(package, out label) ? label : package }, { "banner", false } });
            }
            return new Dictionary<string, object> { { "apps", apps } };
        }

        void Wire()
        {
            Find<CheckBox>("AppsOnlyCheck").Click += delegate
            {
                loadedFromStick = false; // nach dem Umschalten neu verbinden
                ShowMode();
                Say(AppsOnly ? "Nur Apps verwalten: Es wird nichts an der Startseite geändert." : "Gestalten: Bitte neu verbinden.");
            };
            ShowMode();
            WireDrag();
            Find<Button>("PlusButton").Click += delegate { ShowAddMenu(); };
            WireBackground();
            var swatches = Find<WrapPanel>("Swatches");
            foreach (string value in Palette)
            {
                string color = value;
                var dot = new Ellipse { Width = 24, Height = 24, Fill = Hex(color), Stroke = Hex("#55E8C9B0"), Margin = new Thickness(0, 0, 8, 8), Cursor = Cursors.Hand };
                dot.MouseLeftButtonUp += delegate { selected.color = color; selected.mode = "color"; Refresh(); };
                swatches.Children.Add(dot);
            }

            var title = Find<TextBox>("TitleBox");
            title.LostKeyboardFocus += delegate { ApplyTitle(); };
            title.KeyDown += delegate(object s, KeyEventArgs e) { if (e.Key == Key.Enter) ApplyTitle(); };

            Find<RadioButton>("ModeOriginal").Checked += delegate { SetMode("original"); };
            Find<RadioButton>("ModeColor").Checked += delegate { SetMode("color"); };
            Find<RadioButton>("ModeImage").Checked += delegate { if (!updating) { if (selected.image == null) ChooseImage(); else SetMode("image"); } };
            Find<Button>("ImageButton").Click += delegate { ChooseImage(); };
            Find<Button>("LeftButton").Click += delegate { Move(-1); };
            Find<Button>("RightButton").Click += delegate { Move(1); };
            Find<Button>("RemoveButton").Click += delegate
            {
                if (selected.id == Catalog.Settings) return;
                designs[selected.id] = selected;
                tiles.Remove(selected);
                Refresh();
            };
            Find<Button>("AddButton").Click += delegate { AddSelected(); };
            Find<ListBox>("AppList").MouseDoubleClick += delegate { AddSelected(); };
            Find<Button>("ResetButton").Click += delegate
            {
                if (!Confirm("Reihenfolge, Namen, Bilder und Hintergrund auf den Standard zurücksetzen?")) return;
                designs.Clear();
                tiles = Catalog.Ids.Select(NewTile).ToList();
                selected = null;
                settings.background = "original";
                Refresh();
            };
            Find<Button>("ConnectButton").Click += async delegate { await Guard(Connect); };
            Find<Button>("ScanButton").Click += async delegate { await ScanNetwork(); };
            Find<Button>("SendButton").Click += async delegate { ApplyTitle(); await Guard(Send); };
            Find<Button>("AppsButton").Click += async delegate
            {
                if (busy) return;
                try { await ShowApps(); }
                catch (AdbException e) { Say("⚠ " + e.Message); }
            };
            Find<Button>("InstallButton").Click += async delegate
            {
                if (busy) return;
                try { await ShowStore(); }
                catch (AdbException e) { Say("⚠ " + e.Message); }
            };
            Find<Button>("DiagnoseButton").Click += async delegate
            {
                if (!Confirm("Diagnose aufzeichnen?\n\nNach OK hast du 30 Sekunden: Drücke am Fernseher die Home-Taste und warte, bis der Fehler passiert.\n\n" +
                    "Gespeichert werden Gerätemodell, Fire-OS-Version und welche Fenster in dieser Zeit aufgehen (also auch App-Namen). Keine Kontodaten.")) return;
                string file = IOPath.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Desktop), "FireTV-Clean-Launcher-Diagnose.txt");
                await Guard(() => Diagnose(file, 30));
            };
            Find<Button>("LayoutButton").Click += delegate { ChooseLayoutAction(Find<Button>("LayoutButton")); };
            Find<Button>("UninstallButton").Click += async delegate
            {
                if (Confirm("Original-Startseite wiederherstellen?\n\nFireTV Clean Launcher wird vom Stick entfernt, Home-Taste und Start gehören wieder Amazon. " +
                    "Kein Werksreset: deine Apps und Anmeldungen bleiben. Deine Kacheln bleiben hier im Programm gespeichert.")) await Guard(Uninstall);
            };
            Window.Closing += delegate { SaveSettings(); };
            // Sanftes Einblenden beim Start.
            Find<Grid>("Root").Opacity = 0;
            Window.Loaded += delegate
            {
                var fade = new System.Windows.Media.Animation.DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(420));
                fade.EasingFunction = new System.Windows.Media.Animation.CubicEase { EasingMode = System.Windows.Media.Animation.EasingMode.EaseOut };
                Find<Grid>("Root").BeginAnimation(UIElement.OpacityProperty, fade);
            };
            Find<Button>("MinButton").Click += delegate { Window.WindowState = WindowState.Minimized; };
            Find<Button>("MaxButton").Click += delegate { Window.WindowState = Window.WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized; };
            Find<Button>("CloseButton").Click += delegate { Window.Close(); };
            Window.StateChanged += delegate
            {
                bool max = Window.WindowState == WindowState.Maximized;
                // Ohne Rahmen ragt das maximierte Fenster ein Stueck ueber den Bildschirm: Rand ausgleichen.
                Find<Grid>("Root").Margin = max ? new Thickness(7) : new Thickness(0);
                Find<Button>("MaxButton").Content = max ? "\u2750" : "\u25A1";
            };
        }

        bool Confirm(string question)
        {
            return MessageBox.Show(Window, question, "FireTV Clean Launcher", MessageBoxButton.YesNo, MessageBoxImage.Question) == MessageBoxResult.Yes;
        }

        void ApplyTitle()
        {
            string value = Find<TextBox>("TitleBox").Text.Trim();
            string title = value.Length == 0 || value == DefaultName(selected.id) ? null : value;
            if (title == selected.title) return;
            selected.title = title;
            Refresh();
        }

        void SetMode(string mode)
        {
            if (updating || selected.mode == mode) return;
            selected.mode = mode;
            Refresh();
        }

        void ChooseImage()
        {
            var dialog = new Microsoft.Win32.OpenFileDialog { Filter = "Bilder|*.png;*.jpg;*.jpeg;*.bmp", Title = "Bild für die Kachel" };
            if (dialog.ShowDialog(Window) == true)
            {
                // Kopie behalten, damit die Kachel auch nach Verschieben der Originaldatei bleibt.
                string copy = IOPath.Combine(dataDir, "images", Guid.NewGuid().ToString("N") + IOPath.GetExtension(dialog.FileName));
                File.Copy(dialog.FileName, copy);
                selected.image = copy;
                selected.mode = "image";
            }
            Refresh();
        }

        void Move(int delta)
        {
            int from = tiles.IndexOf(selected);
            int to = Math.Max(0, Math.Min(tiles.Count - 1, from + delta));
            tiles.RemoveAt(from);
            tiles.Insert(to, selected);
            Refresh();
        }

        void AddSelected()
        {
            var item = Find<ListBox>("AppList").SelectedItem as ListBoxItem;
            if (item == null || item.Tag == null) return;
            AddTile((string)item.Tag);
        }

        // ------------------------------------------------------------ Stick

        void Say(string message)
        {
            Window.Dispatcher.Invoke(new Action(() => Find<TextBlock>("Status").Text = message));
        }

        async Task Guard(Func<Task> action)
        {
            if (busy) return;
            AppsOnlyValue = AppsOnly;
            SetBusy(true);
            try
            {
                SaveSettings();
                await action();
            }
            catch (AdbException e) { Say("⚠ " + e.Message); }
            catch (IOException e) { Say("⚠ Datei-Fehler: " + e.Message); }
            catch (WebException e) { Say("⚠ Download fehlgeschlagen: " + e.Message); }
            catch (Exception e) { Say("⚠ Unerwarteter Fehler: " + e.Message); }
            finally { SetBusy(false); }
        }

        void SetBusy(bool value)
        {
            busy = value;
            Find<ProgressBar>("Progress").Visibility = value ? Visibility.Visible : Visibility.Hidden;
            Find<CheckBox>("AppsOnlyCheck").IsEnabled = !value;
            foreach (string name in new[] { "ConnectButton", "ScanButton", "SendButton", "InstallButton", "AppsButton", "UninstallButton", "DiagnoseButton", "LayoutButton", "ResetButton" }) Find<Button>(name).IsEnabled = !value;
            ShowMode();
        }

        string Ip()
        {
            string ip = Find<TextBox>("IpBox").Text.Trim();
            IPAddress address;
            if (ip.Count(c => c == '.') != 3 || !IPAddress.TryParse(ip, out address))
                throw new AdbException("Bitte eine IP-Adresse wie 192.168.178.50 eingeben.");
            return ip;
        }

        void Open(string ip)
        {
            adb.Device = ip + ":5555";
            compatMode = null;
            adb.StartServer();
            adb.Run("connect", adb.Device);
            string state = adb.Run("-s", adb.Device, "get-state");
            if (state == "device") return;
            if (state.Contains("unauthorized"))
                throw new AdbException("Bitte am Fernseher „Von diesem Computer immer zulassen“ bestätigen und dann noch einmal klicken.");
            adb.Run("disconnect", adb.Device);
            throw new AdbException("Keine Verbindung zu " + ip + ". Ist der Stick an, im selben WLAN und ADB-Debugging eingeschaltet?");
        }

        void InstallLauncher()
        {
            var match = Regex.Match(adb.Shell("dumpsys package " + Package), @"versionCode=(\d+)");
            if (match.Success && int.Parse(match.Groups[1].Value) >= ApkVersion) return;
            Say("Installiere FireTV Clean Launcher auf dem Stick …");
            string result = adb.Run("-s", adb.Device, "install", "-r", ApkPath);
            if (result.Contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
                throw new AdbException("Auf dem Stick ist ein anders signierter FireTV Clean Launcher. Bitte zuerst „Original wiederherstellen“.");
            if (!result.Contains("Success")) throw new AdbException("Installation fehlgeschlagen: " + result);
        }

        // Fire OS 6 (Android 7) kennt "content read/write/call" nicht, nur insert und query. Das Programm
        // erkennt das nach dem Verbinden selbst und uebertraegt dann in kleinen Stuecken. Zum Ausprobieren
        // auf neuen Geraeten laesst sich der Weg mit der Umgebungsvariable LUMEN_COMPAT=1 erzwingen.
        bool? compatMode;
        const int ReadChunk = 96 * 1024;
        const int WriteChunk = 20000; // Windows erlaubt je Befehlszeile rund 32000 Zeichen, Base64 braucht 4/3

        bool Compat()
        {
            if (compatMode == null)
            {
                string help = adb.Shell("content 2>&1");
                compatMode = Environment.GetEnvironmentVariable("LUMEN_COMPAT") == "1"
                    || !(help.Contains("content read") && help.Contains("content write") && help.Contains("content call"));
            }
            return compatMode.Value;
        }

        string DeviceInfo()
        {
            return adb.Shell("getprop ro.product.model").Trim() + ", Android " + adb.Shell("getprop ro.build.version.release").Trim();
        }

        void Fetch(string path, string target)
        {
            if (!Compat())
            {
                adb.Download("content read --uri " + Provider + path, target);
                return;
            }
            using (var file = File.Create(target))
            {
                long offset = 0, total;
                do
                {
                    string reply = adb.Shell("content query --uri '" + Provider + "/get" + path + "?off=" + offset + "&len=" + ReadChunk + "'");
                    var m = Regex.Match(reply, @"data=(.*), total=(-?\d+)\s*$", RegexOptions.Singleline);
                    if (!m.Success || long.Parse(m.Groups[2].Value) < 0)
                        throw new AdbException("Die Datei " + path + " konnte nicht gelesen werden: " + reply);
                    total = long.Parse(m.Groups[2].Value);
                    byte[] part = Convert.FromBase64String(m.Groups[1].Value.Trim());
                    file.Write(part, 0, part.Length);
                    offset += part.Length;
                    if (part.Length == 0) break;
                } while (offset < total);
            }
        }

        // Fuer aeltere Geraete: Stueck fuer Stueck per "content insert", am Ende mit SHA-256 gegengeprueft.
        void StoreInPieces(string local, string path)
        {
            byte[] all = File.ReadAllBytes(local);
            string want = BitConverter.ToString(SHA256.Create().ComputeHash(all)).Replace("-", "").ToLowerInvariant();
            string last = "";
            for (int attempt = 0; attempt < 3; attempt++)
            {
                last = "";
                for (int offset = 0; offset < all.Length; )
                {
                    int count = Math.Min(WriteChunk, all.Length - offset);
                    Say("Übertrage " + path.TrimStart('/') + " … " + (long)offset * 100 / all.Length + " %");
                    last = adb.Shell("content insert --uri '" + Provider + "/put" + path + "' --bind off:l:" + offset
                        + " --bind data:s:" + Convert.ToBase64String(all, offset, count));
                    if (last.Length > 0) break;
                    offset += count;
                }
                if (last.Length == 0)
                {
                    var m = Regex.Match(adb.Shell("content query --uri '" + Provider + "/sha" + path + "'"), "data=([0-9a-f]+),");
                    if (m.Success && m.Groups[1].Value == want) return;
                    last = "Prüfsumme stimmt nicht";
                }
            }
            throw new AdbException("Übertragen fehlgeschlagen (" + path.TrimStart('/') + "). Bitte Stick und WLAN prüfen und noch einmal versuchen. " + last);
        }

        // Neue Anordnung auf dem Stick uebernehmen lassen; liefert "ok" oder die Fehlermeldung.
        string Apply()
        {
            if (!Compat())
            {
                string reply = adb.Shell("content call --uri " + Provider + " --method apply");
                return reply.Contains("result=ok") ? "ok" : reply;
            }
            adb.Shell("content insert --uri '" + Provider + "/apply' --bind x:s:1");
            var m = Regex.Match(adb.Shell("content query --uri '" + Provider + "/result'"), "data=(.*), total=");
            return m.Success ? m.Groups[1].Value.Trim() : "keine Antwort vom Stick";
        }

        // Erst die ganze Datei auf den Stick kopieren, dann dort an Lumen uebergeben. So wartet ADB,
        // bis alles geschrieben ist. Zur Sicherheit wird die Datei danach noch einmal zurueckgelesen.
        void Store(string local, string path)
        {
            if (Compat())
            {
                StoreInPieces(local, path);
                return;
            }
            const string temp = "/data/local/tmp/lumen-upload";
            byte[] expected = File.ReadAllBytes(local);
            string check = IOPath.Combine(dataDir, "check.tmp");
            string result = "";
            for (int attempt = 0; attempt < 3; attempt++)
            {
                result = adb.Run("-s", adb.Device, "push", local, temp);
                if (!result.Contains("pushed")) continue;
                result = adb.Shell("content write --uri " + Provider + path + " < " + temp);
                for (int look = 0; look < 10; look++)
                {
                    Fetch(path, check);
                    if (File.ReadAllBytes(check).SequenceEqual(expected))
                    {
                        File.Delete(check);
                        adb.Shell("rm -f " + temp);
                        return;
                    }
                    System.Threading.Thread.Sleep(500);
                }
            }
            throw new AdbException("Übertragen fehlgeschlagen (" + path.TrimStart('/') + "). Bitte Stick und WLAN prüfen und noch einmal versuchen. " + result);
        }

        bool scanning;

        // Sucht Geraete mit offenem ADB-Port (5555) im lokalen Netz und zeigt sie mit Hostname und IP an.
        async Task ScanNetwork()
        {
            if (busy || scanning) return;
            scanning = true;
            var button = Find<Button>("ScanButton");
            var list = Find<StackPanel>("ScanList");
            button.IsEnabled = false;
            button.Content = "Scanne …";
            list.Children.Clear();
            Say("Suche Fire-TV-Sticks im Netzwerk …");
            try
            {
                List<string[]> found = await Task.Run(() => ScanSticks());
                if (found.Count == 0)
                {
                    Say("Kein Gerät gefunden. Ist der Stick an, im selben WLAN und ADB-Debugging eingeschaltet?");
                    return;
                }
                Say(found.Count + (found.Count == 1 ? " Gerät gefunden. Zum Verbinden anklicken." : " Geräte gefunden. Zum Verbinden anklicken."));
                foreach (string[] device in found)
                {
                    string ip = device[1];
                    var item = new Button { Content = device[0] + "  ·  " + ip, Margin = new Thickness(0, 6, 0, 0), HorizontalContentAlignment = HorizontalAlignment.Left };
                    item.Click += async delegate
                    {
                        Find<TextBox>("IpBox").Text = ip;
                        await Guard(Connect);
                    };
                    list.Children.Add(item);
                }
            }
            catch (Exception e) { Say("⚠ Scan fehlgeschlagen: " + e.Message); }
            finally
            {
                scanning = false;
                button.IsEnabled = true;
                button.Content = "Netzwerk scannen";
            }
        }

        static List<string[]> ScanSticks()
        {
            var prefixes = new HashSet<string>();
            foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                foreach (UnicastIPAddressInformation ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    string[] p = ua.Address.ToString().Split('.');
                    if (p[0] == "169" || p[0] == "127") continue;
                    prefixes.Add(p[0] + "." + p[1] + "." + p[2] + ".");
                }
            }
            var ips = prefixes.SelectMany(prefix => Enumerable.Range(1, 254).Select(i => prefix + i)).ToList();
            var open = new System.Collections.Concurrent.ConcurrentBag<string>();
            Parallel.ForEach(ips, new ParallelOptions { MaxDegreeOfParallelism = 64 }, ip =>
            {
                try
                {
                    using (var client = new TcpClient())
                    {
                        Task connect = client.ConnectAsync(ip, 5555);
                        if (connect.Wait(700) && client.Connected) open.Add(ip);
                    }
                }
                catch { }
            });
            var result = new List<string[]>();
            foreach (string ip in open)
            {
                string name = "";
                try
                {
                    Task<IPHostEntry> lookup = Dns.GetHostEntryAsync(ip);
                    if (lookup.Wait(2000)) name = lookup.Result.HostName ?? "";
                }
                catch { }
                if (name == ip) name = "";
                int dot = name.IndexOf('.');
                if (dot > 0) name = name.Substring(0, dot);
                result.Add(new[] { name.Length == 0 ? "Unbekanntes Gerät" : name, ip });
            }
            Func<string[], bool> fire = d => { string l = d[0].ToLowerInvariant(); return l.Contains("amazon") || l.Contains("fire") || l.StartsWith("aft"); };
            return result.OrderBy(d => fire(d) ? 0 : 1).ThenBy(d => IPAddress.Parse(d[1]).GetAddressBytes().Aggregate(0L, (n, b) => n * 256 + b)).ToList();
        }

        async Task Connect()
        {
            string ip = Ip();
            if (AppsOnly)
            {
                AppsOnlyValue = true;
                Say("Verbinde mit " + ip + " …");
                loadedIp = ip;
                await Task.Run(() => Open(ip));
                await RefreshInstalled();
                loadedFromStick = true;
                Say("✓ Verbunden. " + removable.Count + " selbst installierte Apps. Fire TV bleibt unverändert.");
                return;
            }
            Say("Verbinde mit " + ip + " …");
            string cache = IOPath.Combine(dataDir, "stick");
            Dictionary<string, object> state = null;
            bool home = false;
            string userPackages = "";
            string deviceInfo = "";
            await Task.Run(() =>
            {
                Open(ip);
                InstallLauncher();
                deviceInfo = DeviceInfo();
                Compat();
                Say("Lese Apps und Kacheln vom Stick …");
                state = FetchState(cache);
                foreach (string id in Strings(state, "images"))
                    Fetch("/tile/" + FileName(id), IOPath.Combine(cache, "tiles", FileName(id)));
                if ((bool)state["background"]) Fetch("/background", IOPath.Combine(cache, "background.jpg"));
                // Animation nur holen, wenn sie hier nicht schon vorliegt.
                if (state.ContainsKey("motion") && (bool)state["motion"] && !File.Exists(settings.backgroundMotion ?? ""))
                    Fetch("/motion", IOPath.Combine(cache, "background.motion"));
                home = HomeOn();
                userPackages = adb.Shell("pm list packages -3");
            });
            ReadApps(state, cache, userPackages);
            ReadState(state, cache);
            loadedFromStick = true;
            // Beim ersten Kontakt bleibt der Haken gesetzt, sonst zaehlt der Stand des Sticks.
            if (home) Find<CheckBox>("HomeCheck").IsChecked = true;
            loadedIp = ip;
            selected = null;
            Refresh();
            Say("✓ Verbunden. " + installed.Count + " Apps gefunden. Gestalte die Kacheln und klicke auf „Auf den Stick übertragen“."
                + "\nGerät: " + deviceInfo + (compatMode == true ? " – Kompatibilitätsmodus, die Übertragung dauert etwas länger." : "."));
        }

        static IEnumerable<string> Strings(Dictionary<string, object> map, string key)
        {
            object value;
            if (!map.TryGetValue(key, out value) || value == null) return new string[0];
            return ((System.Collections.ArrayList)value).Cast<string>();
        }

        static string FileName(string id)
        {
            return id.Replace(':', '_') + ".png";
        }

        void ReadApps(Dictionary<string, object> state, string cache, string userPackages)
        {
            installed.Clear();
            banners.Clear();
            foreach (Dictionary<string, object> app in (System.Collections.ArrayList)state["apps"])
            {
                string package = (string)app["package"];
                installed[package] = (string)app["label"];
                if ((bool)app["banner"]) banners[package] = IOPath.Combine(cache, "banners", package + ".png");
            }
            var own = new HashSet<string>(userPackages.Split('\n').Select(line => line.Trim().Replace("package:", "")));
            removable.Clear();
            removable.AddRange(installed.Keys.Where(p => own.Contains(p) && p != Package).OrderBy(p => installed[p]));
        }

        // Liest Apps und Banner vom Stick, ohne die Gestaltung am PC anzufassen.
        Dictionary<string, object> FetchState(string cache)
        {
            if (AppsOnlyValue) return PlainState();
            if (Directory.Exists(cache)) Directory.Delete(cache, true);
            Directory.CreateDirectory(IOPath.Combine(cache, "tiles"));
            Directory.CreateDirectory(IOPath.Combine(cache, "banners"));
            string file = IOPath.Combine(cache, "state.json");
            Fetch("/state", file);
            string json = File.ReadAllText(file, Encoding.UTF8);
            if (!json.StartsWith("{")) throw new AdbException("Die Daten vom Stick konnten nicht gelesen werden: " + json);
            var state = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(json);
            foreach (Dictionary<string, object> app in (System.Collections.ArrayList)state["apps"])
                if ((bool)app["banner"])
                    Fetch("/banner/" + app["package"] + ".png", IOPath.Combine(cache, "banners", app["package"] + ".png"));
            return state;
        }

        void ReadState(Dictionary<string, object> state, string cache)
        {
            if (state.ContainsKey("motion") && (bool)state["motion"])
            {
                if (!File.Exists(settings.backgroundMotion ?? ""))
                {
                    string pulled = IOPath.Combine(cache, "background.motion");
                    var head = new byte[3];
                    using (var stream = File.OpenRead(pulled)) stream.Read(head, 0, 3);
                    string copy = IOPath.Combine(dataDir, "images", "motion-stick-" + Guid.NewGuid().ToString("N") + (head[0] == 'G' ? ".gif" : ".mp4"));
                    File.Copy(pulled, copy);
                    settings.backgroundMotion = copy;
                }
                settings.background = "motion";
                settings.backgroundBright = !(bool)state["dim"];
            }
            else if (!(bool)state["background"]) settings.background = "original";
            else if (!CustomBackground())
            {
                string copy = IOPath.Combine(dataDir, "images", "bg-stick-" + Guid.NewGuid().ToString("N") + ".jpg");
                File.Copy(IOPath.Combine(cache, "background.jpg"), copy);
                settings.background = "image";
                settings.backgroundImage = copy;
                settings.backgroundBright = true;
            }
            foreach (var tile in tiles) designs[tile.id] = tile;
            var titles = (Dictionary<string, object>)state["titles"];
            var images = new HashSet<string>(Strings(state, "images"));
            tiles = Strings(state, "visible").Select(NewTile).ToList();
            foreach (var tile in tiles)
            {
                object title;
                tile.title = titles.TryGetValue(tile.id, out title) ? (string)title : null;
                if (!images.Contains(tile.id))
                {
                    // Auf dem Stick ohne eigenes Bild: hier ebenfalls Original zeigen.
                    tile.mode = "original";
                }
                else if (tile.mode == "original" || (tile.mode == "image" && !File.Exists(tile.image ?? "")))
                {
                    string copy = IOPath.Combine(dataDir, "images", "stick-" + Guid.NewGuid().ToString("N") + ".png");
                    string pulled = IOPath.Combine(cache, "tiles", FileName(tile.id));
                    if (File.Exists(pulled))
                    {
                        File.Copy(pulled, copy);
                        tile.image = copy;
                        tile.mode = "image";
                    }
                }
            }
        }

        // Rendert eine Kachel als 640 x 360 Bild fuer den Stick.
        void Export(Tile tile, string target)
        {
            var face = Face(tile);
            face.Measure(new Size(196, 110));
            face.Arrange(new Rect(0, 0, 196, 110));
            face.UpdateLayout();
            var bitmap = new RenderTargetBitmap(640, 360, 96 * 640 / 196.0, 96 * 360 / 110.0, PixelFormats.Pbgra32);
            bitmap.Render(face);
            var encoder = new PngBitmapEncoder();
            encoder.Frames.Add(BitmapFrame.Create(bitmap));
            using (var file = File.Create(target)) encoder.Save(file);
        }

        async Task Send()
        {
            string ip = Ip();
            if (!loadedFromStick || loadedIp != ip)
            {
                // Vor dem ersten Uebertragen an diesen Stick dessen Apps lesen, das eigene Design behalten.
                var mine = tiles.Select(Copy).ToList();
                string mode = settings.background, picture = settings.backgroundImage;
                string motion = settings.backgroundMotion;
                bool bright = settings.backgroundBright;
                await Connect();
                tiles = mine;
                settings.background = mode;
                settings.backgroundImage = picture;
                settings.backgroundMotion = motion;
                settings.backgroundBright = bright;
                selected = null;
                Refresh();
            }
            bool home = Find<CheckBox>("HomeCheck").IsChecked == true;
            bool raphlex = Find<CheckBox>("RaphlexCheck").IsChecked == true;
            string outbox = IOPath.Combine(dataDir, "outbox");
            if (Directory.Exists(outbox)) Directory.Delete(outbox, true);
            Directory.CreateDirectory(outbox);

            Say("Bereite die Kacheln vor …");
            var images = new List<string>();
            foreach (var tile in tiles)
            {
                bool own = tile.mode == "color" || (tile.mode == "image" && LoadImage(tile.image) != null);
                if (!own) continue;
                Export(tile, IOPath.Combine(outbox, FileName(tile.id)));
                images.Add(tile.id);
            }
            string backgroundFile = null;
            if (CustomBackground())
            {
                backgroundFile = IOPath.Combine(outbox, "background.jpg");
                var encoder = new JpegBitmapEncoder { QualityLevel = 92 };
                encoder.Frames.Add(BitmapFrame.Create(DrawCustomBackground()));
                using (var file = File.Create(backgroundFile)) encoder.Save(file);
            }
            var config = new Dictionary<string, object>
            {
                { "background", backgroundFile != null },
                { "motion", MotionBackground() },
                { "dim", !settings.backgroundBright },
                { "visible", tiles.Select(t => t.id).ToList() },
                { "hidden", Catalog.Ids.Where(id => id != Catalog.Settings && tiles.All(t => t.id != id)).ToList() },
                { "titles", tiles.Where(t => !string.IsNullOrWhiteSpace(t.title)).ToDictionary(t => t.id, t => t.title) },
                { "images", images }
            };
            string motionFile = MotionBackground() ? settings.backgroundMotion : null;
            string configFile = IOPath.Combine(outbox, "config.json");
            File.WriteAllText(configFile, new JavaScriptSerializer().Serialize(config), new UTF8Encoding(false));

            await Task.Run(() =>
            {
                Open(ip);
                InstallLauncher();
                if (raphlex && !adb.Shell("pm list packages " + Raphlex).Contains(Raphlex)) InstallRaphlex();
                Say("Übertrage die Startseite …");
                foreach (string id in images) Store(IOPath.Combine(outbox, FileName(id)), "/tile/" + FileName(id));
                if (backgroundFile != null) Store(backgroundFile, "/background");
                if (motionFile != null) Store(motionFile, "/motion");
                Store(configFile, "/config");
                string applied = Apply();
                if (applied != "ok") throw new AdbException("Der Stick hat die Startseite nicht übernommen: " + applied);
                SetHomeService(home);
                adb.Shell("am start -n " + Package + "/.MainActivity");
            });
            SaveSettings();
            Say("✓ Fertig! Die Startseite ist auf dem Fernseher" + (home ? " und übernimmt Home-Taste und Start." : "."));
        }

        static Tile Copy(Tile t)
        {
            return new Tile { id = t.id, title = t.title, mode = t.mode, color = t.color, image = t.image };
        }

        // Schaltet den Home-Dienst ein oder aus, andere Bedienungshilfen bleiben erhalten.
        // Auf Android 7 (Fire OS 6) wirft das System die Bedienungshilfe sofort wieder hinaus; dort
        // uebernimmt die Home-Wache des Launchers ueber Nutzungszugriff und Einblendungen.
        const string Pkg = "de.lumen.launcher";

        bool HomeOn()
        {
            return adb.Shell("settings get secure enabled_accessibility_services").Contains(Service)
                || adb.Shell("appops get " + Pkg + " GET_USAGE_STATS").Contains("allow");
        }

        void SetHomeService(bool enabled)
        {
            string current = adb.Shell("settings get secure enabled_accessibility_services");
            var services = current.Split(':').Where(s => s.Length > 0 && s != "null").ToList();
            if (!enabled)
            {
                adb.Shell("appops set " + Pkg + " GET_USAGE_STATS default");
                adb.Shell("appops set " + Pkg + " SYSTEM_ALERT_WINDOW default");
                adb.Shell("am stopservice -n " + Pkg + "/.HomeWatch");
            }
            if (services.Contains(Service) == enabled) return;
            if (enabled) services.Add(Service); else services.Remove(Service);
            if (services.Count == 0)
            {
                adb.Shell("settings delete secure enabled_accessibility_services");
                adb.Shell("settings put secure accessibility_enabled 0");
            }
            else
            {
                adb.Shell("settings put secure enabled_accessibility_services " + string.Join(":", services));
                adb.Shell("settings put secure accessibility_enabled 1");
            }
            if (!enabled) return;
            System.Threading.Thread.Sleep(1500);
            if (adb.Shell("settings get secure enabled_accessibility_services").Contains(Service)) return;
            int sdk;
            int.TryParse(adb.Shell("getprop ro.build.version.sdk").Trim(), out sdk);
            if (sdk > 0 && sdk < 26)
            {
                adb.Shell("appops set " + Pkg + " GET_USAGE_STATS allow");
                adb.Shell("appops set " + Pkg + " SYSTEM_ALERT_WINDOW allow");
                adb.Shell("am startservice -n " + Pkg + "/.HomeWatch");
            }
        }

        void InstallRaphlex()
        {
            string abi = adb.Shell("getprop ro.product.cpu.abi");
            if (abi != "arm64-v8a" && abi != "armeabi-v7a") abi = "universal";
            string name = "Raphlex-android-" + abi + ".apk";
            const string release = "https://github.com/RapHuhn2000/Raphlex/releases/latest/download/";
            Say("Lade Raphlex herunter (ca. 40 MB) …");
            ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
            string target = IOPath.Combine(dataDir, "outbox", name);
            using (var client = new WebClient())
            {
                client.Headers.Add("User-Agent", "LumenStudio");
                string sums = client.DownloadString(release + "SHA256SUMS.txt");
                client.Headers.Add("User-Agent", "LumenStudio");
                client.DownloadFile(release + name, target);
                string hash;
                using (var sha = SHA256.Create())
                using (var file = File.OpenRead(target))
                    hash = BitConverter.ToString(sha.ComputeHash(file)).Replace("-", "").ToLowerInvariant();
                if (!sums.ToLowerInvariant().Contains(hash)) throw new AdbException("Die Prüfsumme von Raphlex stimmt nicht, nicht installiert.");
            }
            Say("Installiere Raphlex …");
            string result = adb.Run("-s", adb.Device, "install", "-r", target);
            if (!result.Contains("Success")) throw new AdbException("Raphlex konnte nicht installiert werden: " + result);
        }

        async Task Uninstall()
        {
            string ip = Ip();
            Say("Entferne FireTV Clean Launcher …");
            await Task.Run(() =>
            {
                Open(ip);
                SetHomeService(false);
                string result = adb.Run("-s", adb.Device, "uninstall", Package);
                if (!result.Contains("Success")) throw new AdbException("Entfernen fehlgeschlagen: " + result);
            });
            loadedFromStick = false;
            Say("✓ Original wiederhergestellt. FireTV Clean Launcher ist entfernt, die Home-Taste führt wieder zur Amazon-Seite.");
        }

        // Zeichnet auf, was beim Druecken der Home-Taste auf dem Fernseher passiert.
        async Task Diagnose(string file, int seconds)
        {
            string ip = Ip();
            var report = new StringBuilder();
            await Task.Run(() =>
            {
                Open(ip);
                // Aelteres Lumen aktualisieren, damit der Dienst mitschreibt.
                if (adb.Shell("pm list packages " + Package).Contains(Package))
                {
                    InstallLauncher();
                    adb.Shell("am start -n " + Package + "/.MainActivity");
                }
                report.AppendLine("Diagnose FireTV Clean Launcher " + DateTime.Now.ToString("dd.MM.yyyy HH:mm"));
                foreach (string property in new[] { "ro.product.model", "ro.build.version.sdk", "ro.build.version.name" })
                    report.AppendLine(property + " = " + adb.Shell("getprop " + property).Trim());
                report.AppendLine("Launcher " + Regex.Match(adb.Shell("dumpsys package " + Package), @"versionCode=\d+").Value);
                report.AppendLine("Dienste: " + adb.Shell("settings get secure enabled_accessibility_services").Trim()
                    + " | aktiv: " + adb.Shell("settings get secure accessibility_enabled").Trim());
                adb.Shell("logcat -c");
                adb.Shell("input keyevent KEYCODE_WAKEUP");
                for (int left = seconds; left > 0; left -= 2)
                {
                    Say("Aufzeichnung läuft, noch " + left + " Sekunden: jetzt am Fernseher Home drücken.");
                    string focus = Regex.Match(adb.Shell("dumpsys window"), @"mCurrentFocus=.*?u0 ([^}\s]+)").Groups[1].Value;
                    report.AppendLine(DateTime.Now.ToString("HH:mm:ss") + " vorne: " + focus);
                    System.Threading.Thread.Sleep(1500);
                }
                report.AppendLine("--- Protokoll ---");
                foreach (string line in adb.Shell("logcat -d -v time").Split('\n'))
                    if (Regex.IsMatch(line, @"START u0|I/Lumen\b|am_resume_activity|am_focused|wm_set_resumed|HOME_PRESSED|Background activity|delaying|Lumen.*(Exception|Error)"))
                        report.AppendLine(Regex.Replace(line.TrimEnd(), @" dat=\S+", ""));
            });
            File.WriteAllText(file, report.ToString(), Encoding.UTF8);
            Say("✓ Diagnose gespeichert: " + file);
        }

        // ------------------------------------------------------------ Apps installieren

        // Name, Paketname: fuehrt auf dem Fernseher direkt zur Appstore-Seite.
        static readonly string[,] StoreApps =
        {
            { "Twitch", "tv.twitch.android.viewer" }, { "Netflix", "com.netflix.ninja" },
            { "YouTube", "com.amazon.firetv.youtube" }, { "Disney+", "com.disney.disneyplus" },
            { "Spotify", "com.spotify.tv.android" }, { "ARD Mediathek", "de.swr.ard.avp.mobile.android.amazon" },
            { "ZDFmediathek", "com.zdf.android.mediathek" }, { "ServusTV On", "com.mautilus.servus.amazonfiretv" },
            { "Plex", "com.plexapp.android" }, { "Pluto TV", "tv.pluto.android" },
            { "VLC", "org.videolan.vlc" }, { "Downloader", "com.esaba.downloader" }
        };

        // Paketname oder Amazon-Link mit Artikelnummer; sonst null.
        static string StoreLink(string input)
        {
            var asin = Regex.Match(input, @"/(?:dp|product)/([A-Z0-9]{10})");
            if (asin.Success) return "amzn://apps/android?asin=" + asin.Groups[1].Value;
            return Regex.IsMatch(input, @"^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$") ? "amzn://apps/android?p=" + input : null;
        }

        async Task OpenStorePage(string link)
        {
            await Task.Run(() =>
            {
                Open(loadedIp);
                adb.Shell("input keyevent KEYCODE_WAKEUP");
                adb.Shell("am start -a android.intent.action.VIEW -d '" + link + "'");
            });
            Say("✓ Die Appstore-Seite ist auf dem Fernseher. Dort mit der Fernbedienung „Herunterladen“ drücken.");
        }

        // Lumen kurz abschalten, damit die Amazon-Oberflaeche samt Appstore bedienbar ist.
        async Task Browse()
        {
            bool was = false;
            await Task.Run(() =>
            {
                Open(loadedIp);
                was = HomeOn();
                SetHomeService(false);
                adb.Shell("input keyevent KEYCODE_WAKEUP");
                adb.Shell("input keyevent KEYCODE_HOME");
            });
            try
            {
                MessageBox.Show(Window, "FireTV Clean Launcher ist pausiert: Am Fernseher kannst du jetzt ganz normal im Appstore suchen und installieren.\n\n" +
                    "Klicke auf OK, wenn du fertig bist. Dann übernimmt FireTV Clean Launcher wieder.", "Stöbern", MessageBoxButton.OK, MessageBoxImage.Information);
            }
            finally
            {
                SetHomeService(was);
                adb.Shell("am start -n " + Package + "/.MainActivity");
            }
            Say("✓ FireTV Clean Launcher ist wieder aktiv.");
        }

        async Task RefreshInstalled()
        {
            string cache = IOPath.Combine(dataDir, "stick");
            Dictionary<string, object> state = null;
            string userPackages = "";
            await Task.Run(() =>
            {
                Open(loadedIp);
                Say("Lese die App-Liste neu …");
                state = FetchState(cache);
                userPackages = adb.Shell("pm list packages -3");
            });
            ReadApps(state, cache, userPackages);
            Refresh();
        }

        async Task ShowStore()
        {
            string ip = Ip();
            if (!loadedFromStick || loadedIp != ip)
            {
                await Guard(Connect);
                if (!loadedFromStick || loadedIp != ip) return;
            }

            var dialog = new Window
            {
                Title = "Apps holen", Width = 460, Height = 620, Owner = Window,
                WindowStartupLocation = WindowStartupLocation.CenterOwner, Background = Hex("#1B1528"),
                Foreground = Hex("#F5EFE8"), FontFamily = Window.FontFamily
            };
            dialog.Resources.MergedDictionaries.Add(Window.Resources);

            var list = new ListBox { Background = Hex("#110D1C"), Foreground = Hex("#F5EFE8"), BorderBrush = Hex("#33E8C9B0") };
            for (int i = 0; i < StoreApps.GetLength(0); i++)
            {
                string name = StoreApps[i, 0], package = StoreApps[i, 1];
                list.Items.Add(new ListBoxItem
                {
                    Content = name + (installed.ContainsKey(package) ? "   ✓ installiert" : ""),
                    Tag = package, Padding = new Thickness(10, 6, 10, 6), Foreground = Hex("#F5EFE8")
                });
            }

            var hint = new TextBlock
            {
                Text = "App wählen, dann öffnet sich ihre Appstore-Seite auf dem Fernseher. Dort „Herunterladen“ drücken.",
                TextWrapping = TextWrapping.Wrap, Foreground = Hex("#B8ABC4"), Margin = new Thickness(0, 0, 0, 12)
            };
            var bottom = new StackPanel();
            bottom.Children.Add(new TextBlock { Text = "Andere App: Link von amazon.de oder Paketname", Foreground = Hex("#B8ABC4"), Margin = new Thickness(0, 12, 0, 6) });
            var other = new TextBox();
            var open = new Button { Content = "Auf dem Fernseher öffnen", Margin = new Thickness(0, 8, 0, 0) };
            var browse = new Button { Content = "Im Appstore stöbern (Launcher pausiert)", Margin = new Thickness(0, 16, 0, 0) };
            var file = new Button { Content = "APK-Datei vom PC installieren…", Margin = new Thickness(0, 8, 0, 0) };
            bottom.Children.Add(other);
            bottom.Children.Add(open);
            bottom.Children.Add(browse);
            bottom.Children.Add(file);

            string action = null, link = null;
            list.SelectionChanged += delegate { other.Text = ""; };
            open.Click += delegate
            {
                var item = list.SelectedItem as ListBoxItem;
                string input = other.Text.Trim();
                if (input.Length == 0 && item != null) input = (string)item.Tag;
                link = StoreLink(input);
                if (link == null) { MessageBox.Show(dialog, "Bitte eine App aus der Liste wählen oder einen Amazon-Link bzw. Paketnamen eingeben.", "Apps holen"); return; }
                action = "open";
                dialog.Close();
            };
            browse.Click += delegate { action = "browse"; dialog.Close(); };
            file.Click += delegate { action = "file"; dialog.Close(); };

            var panel = new DockPanel { Margin = new Thickness(18) };
            DockPanel.SetDock(hint, Dock.Top);
            DockPanel.SetDock(bottom, Dock.Bottom);
            panel.Children.Add(hint);
            panel.Children.Add(bottom);
            panel.Children.Add(list);
            dialog.Content = panel;
            dialog.ShowDialog();

            if (action == "file") await ChooseAndInstall();
            else if (action == "browse")
            {
                await Guard(Browse);
                await Guard(RefreshInstalled);
            }
            else if (action == "open")
            {
                await Guard(() => OpenStorePage(link));
                if (Find<TextBlock>("Status").Text.StartsWith("✓") &&
                    MessageBox.Show(Window, "Wenn die App fertig geladen ist, klicke auf OK. Dann wird die App-Liste neu gelesen.",
                        "Apps holen", MessageBoxButton.OKCancel) == MessageBoxResult.OK)
                    await Guard(RefreshInstalled);
            }
        }

        async Task ChooseAndInstall()
        {
            string ip = Ip();
            var dialog = new Microsoft.Win32.OpenFileDialog { Filter = "Android-Apps (*.apk)|*.apk", Title = "Apps für den Fire TV wählen", Multiselect = true };
            if (dialog.ShowDialog(Window) != true) return;
            string names = string.Join("\n", dialog.FileNames.Select(f => "• " + IOPath.GetFileName(f)));
            if (!Confirm("Diese Dateien auf dem Stick installieren?\n\n" + names + "\n\nInstalliere nur Apps aus Quellen, denen du vertraust.")) return;
            if (!loadedFromStick || loadedIp != ip)
            {
                await Guard(Connect);
                if (!loadedFromStick || loadedIp != ip) return;
            }
            await Guard(() => Install(dialog.FileNames));
        }

        async Task Install(string[] files)
        {
            var done = new List<string>();
            var failed = new List<string>();
            string cache = IOPath.Combine(dataDir, "stick");
            Dictionary<string, object> state = null;
            string userPackages = "";
            await Task.Run(() =>
            {
                Open(loadedIp);
                foreach (string file in files)
                {
                    string name = IOPath.GetFileName(file);
                    Say("Installiere " + name + " …");
                    // Kopie mit einfachem Namen: Sonderzeichen im Dateinamen stoeren ADB sonst.
                    string copy = IOPath.Combine(dataDir, "install.apk");
                    File.Copy(file, copy, true);
                    string result = adb.Run("-s", adb.Device, "install", "-r", copy);
                    File.Delete(copy);
                    if (result.Contains("Success")) done.Add(name);
                    else failed.Add(name + " (" + Reason(result) + ")");
                }
                Say("Lese die App-Liste neu …");
                state = FetchState(cache);
                userPackages = adb.Shell("pm list packages -3");
            });
            ReadApps(state, cache, userPackages);
            Refresh();
            string message = done.Count > 0 ? "✓ Installiert: " + string.Join(", ", done) + ". Neue Apps stehen rechts unter „Weitere Apps“." : "";
            if (failed.Count > 0) message += " ⚠ Nicht installiert: " + string.Join(", ", failed);
            Say(message.Trim());
        }

        static string Reason(string result)
        {
            if (result.Contains("NO_MATCHING_ABIS")) return "passt nicht zum Prozessor des Sticks, „armeabi-v7a“ wählen";
            if (result.Contains("OLDER_SDK")) return "braucht eine neuere Android-Version";
            if (result.Contains("UPDATE_INCOMPATIBLE")) return "schon in anderer Signatur installiert";
            if (result.Contains("VERSION_DOWNGRADE")) return "eine neuere Version ist schon installiert";
            if (result.Contains("INSUFFICIENT_STORAGE")) return "zu wenig Speicher";
            if (result.Contains("MISSING_SPLIT")) return "Teil eines App-Pakets, keine vollständige APK";
            var match = Regex.Match(result, "INSTALL_[A-Z_]+");
            return match.Success ? match.Value : "keine gültige APK";
        }

        // ------------------------------------------------------------ Apps deinstallieren

        async Task ShowApps()
        {
            string ip = Ip();
            if (!loadedFromStick || loadedIp != ip)
            {
                await Guard(Connect);
                if (!loadedFromStick || loadedIp != ip) return;
            }

            var list = new ListBox { Background = Hex("#110D1C"), Foreground = Hex("#F5EFE8"), BorderBrush = Hex("#33E8C9B0") };
            foreach (string package in removable)
            {
                var row = new StackPanel();
                row.Children.Add(new TextBlock { Text = installed[package], FontSize = 14 });
                row.Children.Add(new TextBlock { Text = package, FontSize = 11, Foreground = Hex("#B8ABC4") });
                list.Items.Add(new ListBoxItem { Content = row, Tag = package, Padding = new Thickness(10, 6, 10, 6) });
            }

            var dialog = new Window
            {
                Title = "Apps vom Stick deinstallieren", Width = 460, Height = 560, Owner = Window,
                WindowStartupLocation = WindowStartupLocation.CenterOwner, Background = Hex("#1B1528"),
                Foreground = Hex("#F5EFE8"), FontFamily = Window.FontFamily
            };
            dialog.Resources.MergedDictionaries.Add(Window.Resources);

            var hint = new TextBlock
            {
                Text = "Nur selbst installierte Apps. Die System-Apps von Amazon (auch Prime Video) bleiben geschützt.",
                TextWrapping = TextWrapping.Wrap, Foreground = Hex("#B8ABC4"), Margin = new Thickness(0, 0, 0, 12)
            };
            var remove = new Button { Content = "Ausgewählte App deinstallieren…", Margin = new Thickness(0, 12, 0, 0), IsEnabled = false };
            list.SelectionChanged += delegate { remove.IsEnabled = list.SelectedItem != null; };
            string chosen = null;
            remove.Click += delegate
            {
                var package = (string)((ListBoxItem)list.SelectedItem).Tag;
                string question = "„" + installed[package] + "“ wirklich vom Stick deinstallieren?\n\n" +
                    "Anmeldung und Daten der App werden gelöscht. Das lässt sich nicht rückgängig machen; " +
                    "die App müsste neu installiert werden.";
                if (MessageBox.Show(dialog, question, "Deinstallieren", MessageBoxButton.YesNo, MessageBoxImage.Warning, MessageBoxResult.No) != MessageBoxResult.Yes) return;
                chosen = package;
                dialog.Close();
            };

            var panel = new DockPanel { Margin = new Thickness(18) };
            DockPanel.SetDock(hint, Dock.Top);
            DockPanel.SetDock(remove, Dock.Bottom);
            panel.Children.Add(hint);
            panel.Children.Add(remove);
            panel.Children.Add(list);
            dialog.Content = panel;
            dialog.ShowDialog();

            if (chosen != null) await Guard(() => RemoveApp(chosen));
        }

        async Task RemoveApp(string package)
        {
            if (!removable.Contains(package)) throw new AdbException("Diese App darf nicht deinstalliert werden.");
            string label = installed[package];
            Say("Deinstalliere " + label + " …");
            await Task.Run(() =>
            {
                Open(loadedIp);
                string result = adb.Run("-s", adb.Device, "uninstall", package);
                if (!result.Contains("Success")) throw new AdbException(label + " konnte nicht deinstalliert werden: " + result);
            });
            removable.Remove(package);
            installed.Remove(package);
            banners.Remove(package);
            tiles.RemoveAll(t => t.id == Catalog.Custom + package);
            designs.Remove(Catalog.Custom + package);
            Refresh();
            Say("✓ " + label + " wurde deinstalliert. Mit „Auf den Stick übertragen“ wird die Startseite angepasst.");
        }

        // ------------------------------------------------------------ Hintergrund (wie auf dem Fernseher)

        static ImageSource DrawBackdrop()
        {
            const double w = 960, h = 540;
            var visual = new DrawingVisual();
            using (var dc = visual.RenderOpen())
            {
                var screen = new Rect(0, 0, w, h);
                var ground = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(0, 1) };
                ground.GradientStops.Add(new GradientStop(Color.FromRgb(0x05, 0x06, 0x0C), 0));
                ground.GradientStops.Add(new GradientStop(Color.FromRgb(0x09, 0x0A, 0x15), 0.5));
                ground.GradientStops.Add(new GradientStop(Color.FromRgb(0x0B, 0x08, 0x17), 1));
                dc.DrawRectangle(ground, null, screen);
                Glow(dc, -w * 0.05, h * 1.05, h * 0.9, Color.FromArgb(0x2E, 0x2D, 0xD4, 0xBF));
                Glow(dc, w * 1.05, -h * 0.05, h * 0.9, Color.FromArgb(0x33, 0x7C, 0x3A, 0xED));
                Glow(dc, w * 0.55, h * 0.45, h * 0.8, Color.FromArgb(0x0F, 0x81, 0x8C, 0xF8));

                long seed = 11;
                Func<double> random = () => { seed = (seed * 1103515245L + 12345L) & 0x7fffffffL; return seed / (double)0x7fffffff; };
                const int cols = 11, rows = 7;
                double cw = w / cols, ch = h / rows;
                var nodes = new List<double[]>();
                for (int y = 0; y < rows; y++)
                    for (int x = 0; x < cols; x++)
                    {
                        if (random() < 0.18) continue;
                        double nx = (x + 0.15 + random() * 0.7) * cw;
                        double ny = (y + 0.15 + random() * 0.7) * ch;
                        nodes.Add(new[] { nx, ny, 1.2 + random() * 2.2 });
                    }
                double max = (cw + ch) * 0.75;
                for (int i = 0; i < nodes.Count; i++)
                    for (int j = i + 1; j < nodes.Count; j++)
                    {
                        var a = new Point(nodes[i][0], nodes[i][1]);
                        var b = new Point(nodes[j][0], nodes[j][1]);
                        double d = (a - b).Length;
                        if (d > max) continue;
                        dc.DrawLine(new Pen(new SolidColorBrush(Color.FromArgb((byte)((1 - d / max) * 0.16 * 255), 120, 200, 230)), 0.8), a, b);
                    }
                foreach (var node in nodes)
                {
                    bool bright = node[2] > 2.8;
                    var at = new Point(node[0], node[1]);
                    dc.DrawEllipse(new SolidColorBrush(Color.FromArgb((byte)(bright ? 26 : 13), 110, 200, 230)), null, at, node[2] * 3.2, node[2] * 3.2);
                    dc.DrawEllipse(new SolidColorBrush(Color.FromArgb((byte)(bright ? 140 : 82), 150, 215, 240)), null, at, node[2], node[2]);
                }
            }
            var bitmap = new RenderTargetBitmap(1920, 1080, 192, 192, PixelFormats.Pbgra32);
            bitmap.Render(visual);
            return bitmap;
        }

        static void Glow(DrawingContext dc, double x, double y, double radius, Color color)
        {
            var brush = new RadialGradientBrush(color, Color.FromArgb(0, color.R, color.G, color.B));
            dc.DrawEllipse(brush, null, new Point(x, y), radius, radius);
        }

        // ------------------------------------------------------------ Selbsttest (ohne Mausbedienung)

        // --test <ip> <fenster.png> <demo|restore>: verbindet, aendert zwei Kacheln bzw. stellt den Standard her.
        public async Task<string> Test(string ip, string screenshot, string mode)
        {
            Find<TextBox>("IpBox").Text = ip;
            if (mode == "probe" || mode == "bg" || mode == "bgoff" || mode == "rows" || mode == "install" || mode == "store") await Guard(Connect);
            var log = "connect: " + Find<TextBlock>("Status").Text;
            if (mode == "update")
            {
                // screenshot + ".api" enthaelt die Adresse der lokalen Test-Quelle.
                testUpdate = true;
                updateApi = File.ReadAllText(screenshot + ".api").Trim();
                await CheckUpdate(true);
                return "update: " + Find<TextBlock>("Status").Text;
            }
            if (mode == "shot")
            {
                // Nur verbinden und das Fenster speichern, am Stick wird nichts geaendert.
                await Guard(Connect);
                selected = tiles.FirstOrDefault();
                Find<TextBox>("IpBox").Text = "192.168.178.50"; // Beispiel statt der echten Adresse
                Refresh();
                goto capture;
            }
            if (mode == "motion")
            {
                // screenshot + ".src" ist die Animation (.gif oder .mp4).
                await Guard(Connect);
                settings.background = "motion";
                settings.backgroundMotion = File.Exists(screenshot + ".src.gif") ? screenshot + ".src.gif" : screenshot + ".src.mp4";
                settings.backgroundBright = false;
                Refresh();
                await Guard(Send);
                return "motion: " + Find<TextBlock>("Status").Text;
            }
            if (mode == "diag")
            {
                await Guard(() => Diagnose(screenshot + ".txt", 14));
                return "diag: " + Find<TextBlock>("Status").Text;
            }
            if (mode == "appsonly")
            {
                const string sample = "de.lumen.probe";
                Find<CheckBox>("AppsOnlyCheck").IsChecked = true;
                loadedFromStick = false;
                ShowMode();
                await Guard(Connect);
                var report = "connect: " + Find<TextBlock>("Status").Text + "\nÜbertragen aktiv: " + Find<Button>("SendButton").IsEnabled;
                await Guard(() => Install(new[] { screenshot + ".apk" }));
                report += "\ninstall: " + Find<TextBlock>("Status").Text + " / in Liste: " + removable.Contains(sample);
                await Guard(() => RemoveApp(sample));
                report += "\nremove: " + Find<TextBlock>("Status").Text + " / noch in Liste: " + removable.Contains(sample);
                return report;
            }
            if (mode == "remove")
            {
                await Guard(Uninstall);
                return "remove: " + Find<TextBlock>("Status").Text;
            }
            if (mode == "fresh")
            {
                // Neuer Stick: ohne vorheriges Verbinden direkt uebertragen.
                loadedFromStick = false;
                tiles = Catalog.Ids.Select(NewTile).ToList();
                await Guard(Send);
                return "fresh: " + Find<TextBlock>("Status").Text;
            }
            if (mode == "install")
            {
                await Guard(() => Install(new[] { screenshot + ".apk" }));
                return "install: " + Find<TextBlock>("Status").Text + "\nin Liste: " + removable.Contains("de.lumen.probe");
            }
            if (mode == "store")
            {
                await Guard(() => OpenStorePage(StoreLink("tv.twitch.android.viewer")));
                return "store: " + Find<TextBlock>("Status").Text;
            }
            if (mode == "probe")
            {
                const string probe = "de.lumen.probe";
                log += "\nentfernbar: " + string.Join(", ", removable);
                await Guard(() => RemoveApp(probe));
                return log + "\nremove: " + Find<TextBlock>("Status").Text + "\nnoch in Liste: " + removable.Contains(probe);
            }
            if (mode == "rows")
            {
                // Zehn Kacheln, also drei Reihen.
                foreach (string id in Available().ToList())
                {
                    if (tiles.Count >= 10) break;
                    tiles.Add(NewTile(id));
                }
            }
            else if (mode == "bg" || mode == "bgoff")
            {
                // Aendert nur den Hintergrund, die Kacheln bleiben wie auf dem Stick.
                settings.background = mode == "bg" ? "image" : "original";
                if (mode == "bg") { settings.backgroundImage = screenshot + ".src.png"; settings.backgroundBright = false; }
            }
            else if (mode == "demo")
            {
                var netflix = tiles.First(t => t.id == "netflix");
                netflix.mode = "color";
                netflix.color = "#6441A5";
                netflix.title = "Filme & Serien";
                tiles.Remove(netflix);
                tiles.Insert(0, netflix);
                selected = netflix;
            }
            else
            {
                designs.Clear();
                tiles = Catalog.Ids.Select(NewTile).ToList();
                selected = null;
            }
            Refresh();
            await Guard(Send);
            log += "\nsend: " + Find<TextBlock>("Status").Text;

            capture:
            await Window.Dispatcher.InvokeAsync(() => { }, DispatcherPriority.ApplicationIdle);
            var root = (FrameworkElement)Window.Content;
            var bitmap = new RenderTargetBitmap((int)root.ActualWidth, (int)root.ActualHeight, 96, 96, PixelFormats.Pbgra32);
            var background = new DrawingVisual();
            using (var dc = background.RenderOpen()) dc.DrawRectangle(Window.Background, null, new Rect(0, 0, root.ActualWidth, root.ActualHeight));
            bitmap.Render(background);
            bitmap.Render(root);
            var encoder = new PngBitmapEncoder();
            encoder.Frames.Add(BitmapFrame.Create(bitmap));
            using (var file = File.Create(screenshot)) encoder.Save(file);
            return log;
        }
    }

    static class Program
    {
        [STAThread]
        static void Main(string[] args)
        {
            var app = new Application();
            var studio = new Studio();
            if (args.Length == 4 && args[0] == "--test")
            {
                studio.Window.Loaded += async delegate
                {
                    File.WriteAllText(args[2] + ".log", await studio.Test(args[1], args[2], args[3]), Encoding.UTF8);
                    studio.Window.Close();
                };
            }
            else
            {
                studio.Window.Loaded += async delegate { await studio.StartupWork(); };
            }
            app.Run(studio.Window);
        }
    }
}
