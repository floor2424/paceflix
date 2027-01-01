package io.github.paceflix;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class Models {
    private Models() {}

    public static final class Part {
        public String slug = "";
        public int episodeNum = 1;
        public String title = "";
        public String description = "";
        public String chapters = "";
        public String episodes = "";
        public String durationLabel = "";
        public double durationSec = 0.0;
        public String stillUrl = "";
        public Map<Integer, String> dubStreams = new HashMap<>();
        public Map<Integer, String> ccStreams = new HashMap<>();
        public Map<Integer, String> subStreams = new HashMap<>();
        public boolean hasDub = false;
        public boolean hasSub = false;
        public boolean isCc = false;
        public boolean special = false;
    }

    public static final class Arc {
        public int order = 0;
        public String slug = "";
        public String title = "";
        public String saga = "";
        public boolean special = false;
        public boolean unfinished = false;
        public String description = "";
        public String chapters = "";
        public String episodesCovered = "";
        public String durationLabel = "";
        public String backdropUrl = "";
        public List<Part> onePaceParts = new ArrayList<>();
    }

    public static final class MuhnFile {
        public String id = "";
        public String filename = "";
        public int episodeNum = 1;
        public String mime = "video/mp4";
        public String downloadUrl = "";
    }

    public static final class MuhnFolder {
        public String arcSlug = "";
        public String folderId = "";
        public String folderName = "";
        public List<MuhnFile> files = new ArrayList<>();
        public long updatedAt = 0L;
    }

    public static final class Episode {
        public String episodeKey = "";
        public String arcSlug = "";
        public String arcTitle = "";
        public int episodeNum = 1;
        public String title = "";
        public String description = "";
        public String chapters = "";
        public String episodes = "";
        public String durationLabel = "";
        public double durationSec = 0.0;
        public String stillUrl = "";
        public String source = "onepace"; // onepace | muhn
        public String sourceLabel = "";
        public String audioKind = "dub";
        public boolean isDub = true;
        public int resolution = 1080;
        public List<Integer> availableResolutions = new ArrayList<>();
        public String goHref = "";
        public Map<Integer, String> streams = new HashMap<>();
        public String gdriveId = "";
        public String directUrl = "";
        public String filename = "";
        public String actionLabel = "";
    }

    public static final class Progress {
        public String episodeKey = "";
        public String arcSlug = "";
        public String source = "";
        public int episodeNum = 1;
        public String title = "";
        public double positionSec = 0.0;
        public double durationSec = 0.0;
        public boolean completed = false;
        public long lastWatchedAt = 0L;
    }

    public static final class SkipRule {
        public Double introStart = null;
        public Double introEnd = null;
        public Double outroStart = null;
        public Double outroFromEnd = null;
        public Double quickSkipSeconds = null;
    }

    public static final class SubtitleTrack {
        public String id = "";
        public String label = "";
        public String kind = "";
        public String repoPath = "";

        public SubtitleTrack(String id, String label, String kind, String repoPath) {
            this.id = id;
            this.label = label;
            this.kind = kind;
            this.repoPath = repoPath;
        }
    }

    public static final class SubtitleCue {
        public double start;
        public double end;
        public String htmlText;
        public boolean top;

        public SubtitleCue(double start, double end, String htmlText, boolean top) {
            this.start = start;
            this.end = end;
            this.htmlText = htmlText;
            this.top = top;
        }
    }

    public static final class SubtitlePref {
        public double offsetSec = 0.0;
        public String trackId = "";
    }

    public static final class ResolvedLink {
        public String provider = "";
        public String fileId = "";
        public String fileUrl = "";
        public String fallbackUrl = "";
        public String fileName = "";
        public long fileSize = 0L;
        public String apiKey = "";
    }

    public static final class SeriesProgress {
        public boolean hasProgress = false;
        public int totalEpisodes = 0;
        public int completedEpisodes = 0;
        public int episodesLeft = 0;
        public int priorAssumedCount = 0;
        public String currentArcTitle = "";
        public int currentEpisodeNum = 0;
        public double percentComplete = 0.0;
        public double progressFraction = 0.0;
        public String timeWatchedLabel = "0m";
        public String timeLeftLabel = "0m left";
        public String totalDurationLabel = "0m";
        public int arcsCompleted = 0;
        public int totalArcs = 0;
        public int arcsLeft = 0;
        public boolean isCaughtUp = false;
    }

    public static final class MangaInfo {
        public String id = "sVC2A";
        public String url = "https://atsu.moe/manga/sVC2A";
        public String title = "ONE PIECE";
        public String synopsis = "";
        public String status = "";
        public String released = "";
        public String author = "";
        public String posterUrl = "";
        public String bannerUrl = "";
        public int totalChapters = 0;
    }

    public static final class MangaChapter {
        public String id = "";
        public double number = 1.0;
        public String numberLabel = "1";
        public String title = "";
        public boolean official = false;
        public int pageCount = 0;
        public String scanlator = "";
    }

    public static final class MangaProgress {
        public String chapterId = "";
        public double chapterNum = 0.0;
        public int pageIndex = 0;
        public int pageCount = 0;
        public boolean completed = false;
        public long lastReadAt = 0L;
    }

    public static final class MangaProgressSummary {
        public boolean hasProgress = false;
        public int totalChapters = 0;
        public int completedChapters = 0;
        public int chaptersLeft = 0;
        public int priorAssumedCount = 0;
        public double percentComplete = 0.0;
        public double progressFraction = 0.0;
        public String resumeChapterId = "";
        public String resumeChapterLabel = "1";
        public int resumePage = 0;
        public String latestChapterId = "";
        public String latestChapterLabel = "";
        public boolean isCaughtUp = false;
    }

    public static final class NormalOpInfo {
        public String title = "ONE PIECE";
        public String seriesUrl = "https://animesuge.cz/anime/one-piece-odmau";
        public String description = "";
        public String backdropUrl = "https://image.tmdb.org/t/p/original/a6ptrTUH1c5OdWanjyYtAkOuYD0.jpg";
        public int totalEpisodes = 0;
        public int dubCount = 0;
        public int subCount = 0;
        public String latestLabel = "";
    }

    public static final class NormalOpEpisode {
        public double number = 1.0;
        public String numberLabel = "1";
        public String id = "";
        public String title = "";
        public String malId = "21";
        public String timestamp = "";
        public boolean hasSub = false;
        public boolean hasDub = false;
        public String dataIds = "";
        public String pageUrl = "";
        public String rangeKey = "";
    }

    public static final class NormalOpServer {
        public String type = "dub"; // dub | sub
        public String name = "";
        public String linkId = "";
    }

    public static final class KiwiLink {
        public String quality = "";
        public String url = "";
    }

    public static final class NormalOpProgress {
        public double episodeNum = 0.0;
        public boolean completed = false;
        public long lastWatchedAt = 0L;
    }

    public static final class NormalOpProgressSummary {
        public boolean hasProgress = false;
        public int totalEpisodes = 0;
        public int dubEpisodes = 0;
        public int subEpisodes = 0;
        public int completedEpisodes = 0;
        public int episodesLeft = 0;
        public int priorAssumedCount = 0;
        public double percentComplete = 0.0;
        public double progressFraction = 0.0;
        public double resumeEpisodeNum = 1.0;
        public String resumeEpisodeLabel = "1";
        public double latestEpisodeNum = 0.0;
        public String latestEpisodeLabel = "";
        public boolean isCaughtUp = false;
    }

    public static final class VerificationRequiredException extends Exception {
        public final String verifyUrl;

        public VerificationRequiredException(String message, String verifyUrl) {
            super(message);
            this.verifyUrl = verifyUrl;
        }
    }

    public static String formatTime(double seconds) {
        int s = Math.max(0, (int) Math.round(seconds));
        int h = s / 3600;
        int m = (s % 3600) / 60;
        int sec = s % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, sec);
        }
        return String.format(Locale.US, "%d:%02d", m, sec);
    }

    public static String formatHoursMinutes(double seconds) {
        int s = Math.max(0, (int) Math.round(seconds));
        int h = s / 3600;
        int m = (s % 3600) / 60;
        if (h > 0) {
            return String.format(Locale.US, "%dh %02dm", h, m);
        }
        return String.format(Locale.US, "%dm", m);
    }

    public static String formatBytes(double numBytes) {
        double val = Math.max(0.0, numBytes);
        String[] units = new String[] {"B", "KB", "MB", "GB", "TB"};
        int idx = 0;
        while (val >= 1024.0 && idx < units.length - 1) {
            val /= 1024.0;
            idx++;
        }
        if (idx <= 1) {
            return String.format(Locale.US, "%d %s", Math.round(val), units[idx]);
        }
        return String.format(Locale.US, "%.1f %s", val, units[idx]);
    }
}
