package tel.eden.mod.chat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;

/**
 * Detects guild raid completions in Wynncraft system chat and extracts the party,
 * raid name, and loot. Wynncraft sends these as multiline aqua announcements with
 * private-use glyph prefixes. The party is 1-4 players and the claimed loot varies
 * (any of aspects, emeralds, guild experience, seasonal rating may be present or
 * absent, in any order), e.g.:
 *
 * <pre>
 *   Player1, Player2, and Player3 finished Nest of the Grootslangs and claimed
 *   2x Aspects, 2048x Emeralds, +633m Guild Experience, and +440 Seasonal Rating
 *   Player1 finished Nest of the Grootslangs and claimed 2x Aspects,
 *   +158m Guild Experience, and +110 Seasonal Rating
 * </pre>
 *
 * <p>The displayed party names are <em>nicknames</em>; the real account usernames are
 * recovered from each name segment's hover text, exactly as for guild chat
 * ({@link GuildChatParser}).
 */
public final class RaidCompletionParser {
	// The five raids, by the keyword that identifies each in any text that mentions it. The one place
	// raid names are matched from text: the chat announcements here and the Guild Log rows both use it.
	private static final Map<String, String> RAID_BY_KEYWORD = Map.of("grootslang", "Nest of the Grootslangs", "orphion", "Orphion's Nexus of Light", "canyon", "The Canyon Colossus", "nameless", "The Nameless Anomaly", "wartorn", "The Wartorn Palace");
	private static final Pattern RAID_DETECT = Pattern.compile("finished\\s+[^:]{0,30}?(" + String.join("|", RAID_BY_KEYWORD.keySet()) + ")", Pattern.CASE_INSENSITIVE);
	// Detect a raid by "finished" closely followed by a distinctive keyword of one of
	// the five raids. This is robust because the loot — and sometimes the tail of the
	// raid name — is rendered in a custom icon font (private-use glyphs), so the literal
	// "claimed <loot>" text isn't reliably present in the raw chat component (Wynntils
	// only converts the glyphs to readable text after our capture hook runs).
	private static final Pattern NAMES = Pattern.compile("^(.+?)\\s+finished\\b");
	// Loot figures, pulled best-effort (each absent when rendered as glyphs).
	private static final Pattern ASPECTS = Pattern.compile("(\\d+)x Aspects");
	private static final Pattern EMERALDS = Pattern.compile("(\\d+)x Emeralds");
	private static final Pattern GUILD_EXP = Pattern.compile("\\+([\\d.]+)m Guild Experience");
	private static final Pattern SEASONAL_RATING = Pattern.compile("\\+(\\d[\\d,]*) Seasonal Rating");
	private static final Pattern HOVER_REAL_NAME_PATTERN = Pattern.compile("(?:'(?:s)? real (?:user)?name is\\s+|Real Username:\\s*)([a-zA-Z0-9_]{3,16})", Pattern.CASE_INSENSITIVE);
	private static final Pattern IGN = Pattern.compile("[a-zA-Z0-9_]{3,16}");
	private static final Pattern COMMA = Pattern.compile("\\s*,\\s*");
	private static final Pattern PUNCTUATION = Pattern.compile("[,:>]");

	private RaidCompletionParser() {
	}

	private record Segment(String text, Style style, String hover) {
	}

	private record Masked(String text, Set<String> usernames) {
	}

	/** The canonical name of the raid that {@code text} mentions by keyword, if it mentions one. */
	public static Optional<String> raidNameIn(String text) {
		String lower = text.toLowerCase(Locale.ROOT);
		return RAID_BY_KEYWORD.entrySet().stream().filter(entry -> lower.contains(entry.getKey())).map(Map.Entry::getValue).findFirst();
	}

	/** Cheap keyword gate so the regex/cleanup runs only for plausible raid lines. */
	public static boolean isRaidCandidate(Component message) {
		return message != null && message.getString().contains("finished");
	}

	/** Parse a system-chat component, returning a raid completion if it is one. */
	public static Optional<RaidCompletion> parse(Component message) {
		if (!isRaidCandidate(message)) {
			return Optional.empty();
		}
		// Flatten color codes/formatting for regex parsing
		String rawText = message.getString();
		String cleaned = ChatText.normalize(rawText).replace(",and ", ", and ");
		if (cleaned.contains("shouts:")) {
			return Optional.empty();
		}
		Matcher detect = RAID_DETECT.matcher(cleaned);
		if (!detect.find()) {
			return Optional.empty();
		}
		String raidName = RAID_BY_KEYWORD.get(detect.group(1).toLowerCase(Locale.ROOT));
		// Player chat ("name: message") is rejected on the text as sent: substitution
		// below could rewrite a name span that carries its own colon.
		Matcher sent = NAMES.matcher(cleaned);
		if (raidName == null || !sent.find() || sent.group(1).contains(":") || sent.group(1).contains(">")) {
			return Optional.empty();
		}
		Masked masked = maskNamedSpans(message);
		Matcher names = NAMES.matcher(ChatText.normalize(masked.text()).replace(",and ", ", and "));
		if (!names.find()) {
			return Optional.empty();
		}
		String namesGroup = names.group(1);
		if (namesGroup.contains(":") || namesGroup.contains(">")) {
			return Optional.empty();
		}
		List<String> party = resolveParty(splitNames(namesGroup), message, masked.usernames());
		if (party.isEmpty() || party.size() > 4) {
			return Optional.empty();
		}
		// Loot is best-effort: it's frequently a custom-font glyph run, not literal
		// text, so pull whatever figures are present and default the rest. The
		// per-player reward is fixed backend-side and does not depend on these.
		int aspects = firstInt(ASPECTS, cleaned);
		int emeralds = firstInt(EMERALDS, cleaned);
		String guildExp = firstGroup(GUILD_EXP, cleaned);
		String rating = firstGroup(SEASONAL_RATING, cleaned);
		Integer seasonalRating = rating.isEmpty() ? null : Integer.valueOf(rating.replace(",", ""));
		return Optional.of(new RaidCompletion(party, raidName, aspects, emeralds, guildExp, seasonalRating));
	}

	/** First integer captured by {@code pattern} in {@code text}, or 0 if absent. */
	private static int firstInt(Pattern pattern, String text) {
		Matcher matcher = pattern.matcher(text);
		return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
	}

	/** First group-1 capture of {@code pattern} in {@code text}, or "" if absent. */
	private static String firstGroup(Pattern pattern, String text) {
		Matcher matcher = pattern.matcher(text);
		return matcher.find() ? matcher.group(1) : "";
	}

	private static List<String> splitNames(String namesPart) {
		String canonical = namesPart.replace(", and ", ", ").replace(" and ", ", ").trim();
		List<String> names = new ArrayList<>();
		for (String token : COMMA.split(canonical)) {
			String trimmed = token.trim();
			if (!trimmed.isEmpty()) {
				names.add(trimmed);
			}
		}
		return names;
	}

	private static String cleanName(String name) {
		if (name == null) {
			return null;
		}
		String cleaned = name.replaceAll("&<\\d+>", "").replaceAll("&[a-f0-9k-or]", "");
		int slash = cleaned.indexOf('/');
		if (slash >= 0) {
			cleaned = cleaned.substring(0, slash);
		}
		int paren = cleaned.indexOf('(');
		if (paren >= 0) {
			cleaned = cleaned.substring(0, paren);
		}
		return cleaned.trim();
	}

	private static String hoverUsername(String hover) {
		if (hover == null || hover.isBlank()) {
			return null;
		}
		String text = hover.replace('’', '\'').replace('‘', '\'');
		Matcher matcher = HOVER_REAL_NAME_PATTERN.matcher(text);
		return matcher.find() ? matcher.group(1) : null;
	}

	private static List<Segment> collect(Component message) {
		List<Segment> segments = new ArrayList<>();
		message.visitUnbounded((style, text) -> {
			if (!text.isEmpty()) {
				HoverEvent hover = style.getHoverEvent();
				String hoverStr = (hover instanceof HoverEvent.ShowText showText) ? showText.value().getString() : null;
				segments.add(new Segment(text, style, hoverStr));
			}
			return Optional.empty();
		}, Style.EMPTY);
		return segments;
	}

	/**
	 * The message text with each name span that carries its account name (hover, or an
	 * IGN insertion) replaced by that account name, plus the names substituted.
	 *
	 * <p>A nickname is free text, so splitting the party on {@code ", "} and
	 * {@code " and "} cut one containing " and " into extra "players" — "lightning and
	 * the" came out as lightning + the, and "the" passes as a username. Substituting
	 * first leaves only real separators to split on. Wynncraft wraps long announcements,
	 * which can break one nickname across two spans carrying the same hover; a repeat of
	 * the name just substituted, with only the wrap's whitespace and glyphs between, is
	 * folded into it. Only the names before "finished" are touched, so the raid name and
	 * loot stay as sent.
	 */
	private static Masked maskNamedSpans(Component message) {
		StringBuilder out = new StringBuilder();
		Set<String> usernames = new LinkedHashSet<>();
		String lastName = null;
		boolean onlyFillerSinceLast = false;
		for (Segment seg : collect(message)) {
			if (out.indexOf(" finished") >= 0) {
				out.append(seg.text());
				continue;
			}
			String real = hoverUsername(seg.hover());
			if (real == null && isIgn(seg.style().getInsertion())) {
				real = seg.style().getInsertion();
			}
			// A span carrying punctuation is more than a bare name; swapping it whole would
			// drop the separator, so it keeps its text and the old split handles it.
			if (real == null || seg.text().isBlank() || PUNCTUATION.matcher(seg.text()).find()) {
				out.append(seg.text());
				onlyFillerSinceLast &= isFiller(seg.text());
				continue;
			}
			if (real.equals(lastName) && onlyFillerSinceLast) {
				continue;
			}
			String text = seg.text();
			int start = 0;
			int end = text.length();
			while (start < end && Character.isWhitespace(text.charAt(start))) {
				start++;
			}
			while (end > start && Character.isWhitespace(text.charAt(end - 1))) {
				end--;
			}
			out.append(text, 0, start).append(real).append(text, end, text.length());
			usernames.add(real);
			lastName = real;
			onlyFillerSinceLast = true;
		}
		return new Masked(out.toString(), usernames);
	}

	/** Whether text is only whitespace and invisible glyphs, as a line wrap inserts. */
	private static boolean isFiller(String text) {
		return text.codePoints().allMatch(cp -> Character.isWhitespace(cp) || ChatText.isIgnorable(cp));
	}

	/**
	 * Resolve each displayed party name to a real username using the hover/insertion
	 * metadata carried on the style segments matching the name. Falls back to the
	 * cleaned displayed name when it is already a valid username. Names already
	 * substituted from their span's metadata ({@code known}) are taken as they are.
	 */
	private static List<String> resolveParty(List<String> displayed, Component message, Set<String> known) {
		List<Segment> segments = collect(message);
		Set<String> resolved = new LinkedHashSet<>();
		Set<Integer> usedSegmentIndices = new java.util.HashSet<>();
		for (String name : displayed) {
			String cleanedName = cleanName(name);
			if (cleanedName.isEmpty()) {
				continue;
			}
			if (known.contains(cleanedName)) {
				resolved.add(cleanedName);
				continue;
			}
			String real = null;
			int matchedIndex = -1;

			// Pass 1: try exact match on cleaned segment name
			for (int i = 0; i < segments.size(); i++) {
				if (usedSegmentIndices.contains(i)) {
					continue;
				}
				Segment seg = segments.get(i);
				String cleanedSegText = cleanName(seg.text());
				if (cleanedSegText.equalsIgnoreCase(cleanedName)) {
					String hover = hoverUsername(seg.hover());
					if (hover != null) {
						real = hover;
						matchedIndex = i;
						break;
					}
					String insertion = seg.style().getInsertion();
					if (insertion != null && isIgn(insertion)) {
						real = insertion;
						matchedIndex = i;
						break;
					}
				}
			}

			// Pass 2: partial match fallback (avoid matching single letters to longer segments)
			if (real == null) {
				for (int i = 0; i < segments.size(); i++) {
					if (usedSegmentIndices.contains(i)) {
						continue;
					}
					Segment seg = segments.get(i);
					String cleanedSegText = cleanName(seg.text());
					if (!cleanedSegText.isEmpty() && (cleanedSegText.contains(cleanedName) || cleanedName.contains(cleanedSegText))) {
						if (cleanedName.length() == 1 && !cleanedSegText.equalsIgnoreCase(cleanedName)) {
							continue;
						}
						String hover = hoverUsername(seg.hover());
						if (hover != null) {
							real = hover;
							matchedIndex = i;
							break;
						}
						String insertion = seg.style().getInsertion();
						if (insertion != null && isIgn(insertion)) {
							real = insertion;
							matchedIndex = i;
							break;
						}
					}
				}
			}

			if (real == null && isIgn(cleanedName)) {
				real = cleanedName;
			}
			if (real != null && isIgn(real)) {
				resolved.add(real);
				if (matchedIndex != -1) {
					usedSegmentIndices.add(matchedIndex);
				}
			}
		}
		return List.copyOf(new ArrayList<>(resolved));
	}

	private static boolean isIgn(String value) {
		return value != null && IGN.matcher(value).matches();
	}
}
