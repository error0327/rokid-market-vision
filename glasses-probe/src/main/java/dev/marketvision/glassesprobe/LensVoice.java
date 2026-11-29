package dev.marketvision.glassesprobe;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import java.util.Locale;
import java.util.function.IntConsumer;

final class LensVoice implements AutoCloseable {
    enum Command { COMPARE, CHEAPEST, REPEAT, STOP }

    private final Context context;
    private final Handler handler;
    private final Locale locale;
    private final java.util.function.Consumer<Command> command;
    private final IntConsumer status;
    private SpeechRecognizer recognizer;
    private TextToSpeech speaker;
    private boolean speakReady;
    private String lastSpoken;
    private String deferred;

    LensVoice(Context context, Handler handler, java.util.function.Consumer<Command> command,
              IntConsumer status) {
        this.context = context;
        this.handler = handler;
        this.command = command;
        this.status = status;
        locale = context.getResources().getConfiguration().getLocales().get(0);
    }

    void listen() {
        cancelListening();
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            status.accept(R.string.voice_unavailable);
            return;
        }
        try {
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) { status.accept(R.string.voice_listening); }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rms) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle partial) {}
                @Override public void onEvent(int type, Bundle params) {}

                @Override
                public void onError(int error) {
                    cancelListening();
                    status.accept(R.string.voice_unrecognized);
                }

                @Override
                public void onResults(Bundle results) {
                    cancelListening();
                    var hypotheses = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (hypotheses != null) {
                        for (String phrase : hypotheses) {
                            Command parsed = parse(phrase, locale);
                            if (parsed != null) {
                                command.accept(parsed);
                                return;
                            }
                        }
                    }
                    status.accept(R.string.voice_unrecognized);
                }
            });
            var intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            recognizer.startListening(intent);
        } catch (RuntimeException error) {
            cancelListening();
            status.accept(R.string.voice_unavailable);
        }
    }

    static Command parse(String phrase, Locale locale) {
        String word = phrase.toLowerCase(locale).trim().replaceAll("[.!?؟]+$", "");
        return switch (word) {
            case "compare", "details", "השווה", "השוואה", "פרטים", "قارن", "التفاصيل", "сравнить", "подробности" ->
                Command.COMPARE;
            case "cheapest", "lowest price", "הכי זול", "מחיר נמוך", "الأرخص", "أقل سعر", "дешевле", "самый дешёвый" ->
                Command.CHEAPEST;
            case "repeat", "say again", "חזור", "שוב", "كرر", "أعد", "повтори", "повторить" -> Command.REPEAT;
            case "stop", "stop following", "עצור", "עצירה", "توقف", "إيقاف", "стоп", "остановить" -> Command.STOP;
            default -> null;
        };
    }

    void speak(String text) {
        lastSpoken = text;
        if (speakReady) {
            if (speaker.speak(text, TextToSpeech.QUEUE_FLUSH, null, "market-result") == TextToSpeech.ERROR) {
                status.accept(R.string.voice_unavailable);
            }
        } else if (speaker == null) {
            deferred = text;
            speaker = new TextToSpeech(context.getApplicationContext(), result -> handler.post(() -> {
                if (speaker == null) return;
                if (result == TextToSpeech.SUCCESS && speaker.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE) {
                    var voice = speaker.getVoice();
                    speakReady = voice != null && !voice.isNetworkConnectionRequired();
                }
                String pending = deferred;
                deferred = null;
                if (speakReady && pending != null) speak(pending);
                else if (!speakReady) status.accept(R.string.voice_unavailable);
            }));
        } else if (deferred != null) {
            deferred = text;
        } else {
            status.accept(R.string.voice_unavailable);
        }
    }

    void repeat() {
        if (lastSpoken != null) speak(lastSpoken);
        else status.accept(R.string.voice_no_result);
    }

    private void cancelListening() {
        if (recognizer != null) recognizer.destroy();
        recognizer = null;
    }

    void pause() {
        cancelListening();
        deferred = null;
        if (speaker != null) speaker.stop();
    }

    @Override
    public void close() {
        pause();
        if (speaker != null) speaker.shutdown();
        speaker = null;
        speakReady = false;
    }
}
