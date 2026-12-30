# Сборка Sirin Music для F-Droid

Для F-Droid используется тот же APK, что и в GitHub Releases. Зашифрованный блок Google Play со сведениями о зависимостях отключён. Версия записана в исходниках и одинакова для локальной сборки и GitHub Actions.

Автор в метаданных — **RaineDev**, пакет приложения — `ru.rainedev.sirinmusic`.

## Файлы

| Путь | Содержимое |
| --- | --- |
| `fastlane/metadata/android/ru-RU/` | Русское описание, история изменений, значок и скриншоты |
| `fastlane/metadata/android/en-US/` | Английское описание и история изменений |
| `fdroid/ru.rainedev.sirinmusic.yml` | Рецепт сборки для F-Droid |

В `fastlane` лежат обычные текстовые файлы и изображения; устанавливать Fastlane для их чтения не нужно. Файл `changelogs/12.txt` относится к версии 2.5.0 с кодом `12`.

## Инструменты сборки

Нужны JDK 21, Android SDK Platform 37.0 и Build Tools 37.0.0. Gradle и компиляторы используют один JDK 21. Для Java и Kotlin задана целевая версия байткода 17. Автозагрузка JDK отключена. Рецепт использует JDK из образа F-Droid без дополнительных репозиториев и команд `sudo`.

Без переменных ключа подписи команда создаёт неподписанный APK:

```sh
./gradlew :app:assembleRelease
```

Официальные APK собирает и публикует workflow **Android Release** в GitHub Actions. Он сверяет тег с `versionName` в `app/build.gradle.kts`. Код версии не зависит от номера запуска workflow.

## Подпись и воспроизводимость

Рецепт использует ту же подпись, что и GitHub Releases. Поле `Binaries` указывает на официальный APK, `AllowedAPKSigningKeys` — на SHA-256 его сертификата. Приватный ключ в рецепт не входит.

Воспроизводимость означает, что независимая сборка тех же исходников даёт одинаковый APK. Для проверки берётся официальный APK и неподписанная сборка из того же тега:

```sh
apksigcopier compare --unsigned SirinMusic-2.5.0.apk app-release-unsigned.apk
```

Команда переносит подпись официального APK на пересобранный и проверяет её. Так проверяется совпадение всего APK, включая структуру ZIP. Сравнение только распакованных файлов не даёт такой проверки.

Для сборки используется обычный Git-клон. В проверенном окружении Android Gradle Plugin не прочитал Git revision из worktree и записал другое содержимое `META-INF/version-control-info.textproto`, из-за чего APK отличался от CI.

## Проверка рецепта

В репозитории [fdroiddata](https://gitlab.com/fdroid/fdroiddata) файл рецепта размещается в `metadata/ru.rainedev.sirinmusic.yml`. После публикации тега в поле `commit` указывается полный хеш коммита из `git rev-parse 'v2.5.0^{commit}'`. Описание и изображения берутся из исходников приложения.

```sh
fdroid rewritemeta ru.rainedev.sirinmusic
fdroid lint ru.rainedev.sirinmusic
fdroid checkupdates --allow-dirty ru.rainedev.sirinmusic
fdroid build --server ru.rainedev.sirinmusic:12
```

`fdroid lint` проверяет метаданные. Сборка в окружении F-Droid отдельно проверяет рецепт, доступность инструментов и совпадение с официальным APK.

## Сеть и обновления

Для прослушивания используется сервер [musik](https://github.com/torwin-job/musik), адрес которого задаётся в настройках. Обязательного публичного сервера нет. Google Play Services и Firebase приложению не нужны.

Встроенная проверка обновлений обращается к GitHub API и загружает APK из GitHub Releases. Автоматические проверки по умолчанию выключены. Их можно оставить выключенными и получать обновления через другой источник с той же подписью.

## Документация F-Droid

- [Формат рецепта сборки](https://f-droid.org/docs/Build_Metadata_Reference/)
- [Воспроизводимые сборки и подпись разработчика](https://f-droid.org/docs/Reproducible_Builds/)
