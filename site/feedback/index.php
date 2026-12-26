<?php
// Emails us the feedback that people send from the Slapster app. It isn't kept here.
// The only thing remembered, for a day, is how often each internet address sent
// something, as a hash, so that nobody can flood the mailbox.
declare(strict_types=1);

const MAILBOX = 'appdev@colonialpool.co';
const NEW_ISSUE = 'https://github.com/slackin/Slapster/issues/new';
const MAX_BYTES = 4 * 1024 * 1024;
const MAX_LETTERS = 4000;
const PER_HOUR = 5;
const PER_DAY_FROM_ALL = 100;

function answer(int $status, string $text): never
{
    http_response_code($status);
    header('Content-Type: text/plain; charset=utf-8');
    header('Cache-Control: no-store');
    exit("$text\n");
}

/** A field as a single line without control characters, so that it can't add mail headers. */
function line(array $report, string $name, int $length = 80): string
{
    $value = $report[$name] ?? '';
    if (!is_string($value) || !mb_check_encoding($value, 'UTF-8')) return '';
    return mb_substr(trim(preg_replace('/[\p{C}\p{Z}]+/u', ' ', $value)), 0, $length);
}

/** False if too much was sent lately, from this address or by everyone together. */
function isAllowed(string $address): bool
{
    $folder = ini_get('upload_tmp_dir') ?: sys_get_temp_dir();
    $file = fopen("$folder/slapster-feedback.json", 'c+');
    if ($file === false || !flock($file, LOCK_EX)) return false;
    $now = time();
    $sent = json_decode((string) stream_get_contents($file), true);
    $sent = array_filter(is_array($sent) ? $sent : [], fn($entry) => $now - $entry[0] < 86400);
    $sender = hash('sha256', $address);
    $recent = array_filter($sent, fn($entry) => $entry[1] === $sender && $now - $entry[0] < 3600);
    $isAllowed = count($recent) < PER_HOUR && count($sent) < PER_DAY_FROM_ALL;
    if ($isAllowed) $sent[] = [$now, $sender];
    ftruncate($file, 0);
    rewind($file);
    fwrite($file, json_encode(array_values($sent)));
    fclose($file);
    return $isAllowed;
}

if ($_SERVER['REQUEST_METHOD'] !== 'POST') {
    answer(200, 'The Slapster app sends feedback here. To write to us: https://halcyon.tel/slapster/support/#contact');
}
if ((int) ($_SERVER['CONTENT_LENGTH'] ?? 0) > MAX_BYTES) answer(413, 'Too big');
$report = json_decode((string) file_get_contents('php://input', length: MAX_BYTES + 1), true);
$message = is_array($report) ? ($report['message'] ?? null) : null;
if (!is_string($message) || !mb_check_encoding($message, 'UTF-8') || trim($message) === '') answer(400, 'No message');
$message = mb_substr(trim(str_replace("\r", '', $message)), 0, MAX_LETTERS);

$email = line($report, 'email', 200);
if ($email !== '' && filter_var($email, FILTER_VALIDATE_EMAIL) === false) answer(422, 'Not an email address');

$screenshot = null;
if (is_string($report['screenshot'] ?? null)) {
    $screenshot = base64_decode($report['screenshot'], true);
    $type = $screenshot ? (@getimagesizefromstring($screenshot)[2] ?? null) : null;
    if ($type !== IMAGETYPE_JPEG) answer(400, 'Not a JPEG');
}
if (!isAllowed($_SERVER['REMOTE_ADDR'] ?? '')) answer(429, 'Too much feedback');

$firstLine = line(['message' => strtok($message, "\n")], 'message', 70);
$details = sprintf(
    'Slapster %s, Android %s, %s, %s',
    ...array_map(fn($name) => line($report, $name) ?: '?', ['version', 'android', 'device', 'screen']),
);
$issue = NEW_ISSUE . '?' . http_build_query([
    'title' => $firstLine,
    'body' => mb_substr($message, 0, 1500) . "\n\n---\n$details\nSent from the app.",
]);
$text = "$message\n\n--\n$details\n"
    . ($email === '' ? "They left no email address.\n" : "Reply to this email to answer $email.\n")
    . "\nTo make this a public issue on GitHub, without their address or picture:\n$issue\n";

$boundary = bin2hex(random_bytes(16));
$body = "--$boundary\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\n"
    . chunk_split(base64_encode($text));
if ($screenshot !== null) {
    $body .= "--$boundary\r\nContent-Type: image/jpeg\r\nContent-Transfer-Encoding: base64\r\n"
        . "Content-Disposition: attachment; filename=\"screenshot.jpg\"\r\n\r\n" . chunk_split(base64_encode($screenshot));
}
$headers = [
    'From' => 'Slapster feedback <' . MAILBOX . '>',
    'MIME-Version' => '1.0',
    'Content-Type' => "multipart/mixed; boundary=\"$boundary\"",
    'Auto-Submitted' => 'auto-generated',
];
if ($email !== '') $headers['Reply-To'] = $email;
$subject = mb_encode_mimeheader("Slapster: $firstLine", 'UTF-8', 'B');
if (!mail(MAILBOX, $subject, "$body--$boundary--\r\n", $headers, '-f' . MAILBOX)) answer(500, 'Not sent');
answer(201, 'Sent');
