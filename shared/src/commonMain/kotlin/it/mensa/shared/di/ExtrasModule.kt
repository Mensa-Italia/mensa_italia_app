package it.mensa.shared.di

import it.mensa.shared.changelog.Changelog
import it.mensa.shared.config.DeveloperMessage
import it.mensa.shared.members.BirthdayGreeting
import it.mensa.shared.api.endpoints.AddonsApi
import it.mensa.shared.api.endpoints.LocalOfficesApi
import it.mensa.shared.api.endpoints.CalendarLinksApi
import it.mensa.shared.api.endpoints.DevicesApi
import it.mensa.shared.api.endpoints.DocumentsApi
import it.mensa.shared.api.endpoints.ExAppsApi
import it.mensa.shared.api.endpoints.LocationsApi
import it.mensa.shared.api.endpoints.MetadataApi
import it.mensa.shared.api.endpoints.OrgChartApi
import it.mensa.shared.api.endpoints.NotificationsApi
import it.mensa.shared.api.endpoints.PasskeyApi
import it.mensa.shared.api.endpoints.PodcastsApi
import it.mensa.shared.api.endpoints.QuidApi
import it.mensa.shared.api.endpoints.PaymentMethodsApi
import it.mensa.shared.api.endpoints.ReceiptsApi
import it.mensa.shared.api.endpoints.SearchApi
import it.mensa.shared.api.endpoints.SettingsApi
import it.mensa.shared.api.endpoints.TicketsApi
import it.mensa.shared.api.endpoints.WrapApi
import it.mensa.shared.auth.passkey.PasskeyEnrollmentGate
import it.mensa.shared.auth.passkey.PasskeyRepository
import it.mensa.shared.config.FeatureFlags
import it.mensa.shared.i18n.I18n
import it.mensa.shared.i18n.TranslationLoader
import it.mensa.shared.iqtest.MensaTestClient
import it.mensa.shared.onboarding.OnboardingState
import it.mensa.shared.repository.AddonsRepository
import it.mensa.shared.repository.LocalOfficesRepository
import it.mensa.shared.repository.CalendarLinksRepository
import it.mensa.shared.repository.DevicesRepository
import it.mensa.shared.repository.DocumentsRepository
import it.mensa.shared.repository.ExAppsRepository
import it.mensa.shared.repository.LocationsRepository
import it.mensa.shared.repository.MetadataRepository
import it.mensa.shared.repository.OrgChartRepository
import it.mensa.shared.leaderboard.LeaderboardRepository
import it.mensa.shared.localgroup.LocalGroupRepository
import it.mensa.shared.medals.MedalsHistoryRepository
import it.mensa.shared.medals.MedalsRepository
import it.mensa.shared.medals.RegionMedalsRepository
import it.mensa.shared.repository.NotificationsRepository
import it.mensa.shared.repository.PodcastsRepository
import it.mensa.shared.repository.QuidRepository
import it.mensa.shared.repository.PaymentMethodsRepository
import it.mensa.shared.repository.ReceiptsRepository
import it.mensa.shared.repository.SearchRepository
import it.mensa.shared.repository.TicketsRepository
import it.mensa.shared.repository.WrapRepository
import it.mensa.shared.sse.RealtimeClient
import org.koin.dsl.module

val extrasModule = module {
    // Json is provided by contentModule. PocketBaseClient + HttpClient + MensaDatabase too.

    single { NotificationsApi(get(), get()) }
    single { DevicesApi(get()) }
    single { SettingsApi(get(), get()) }
    single { AddonsApi(get(), get()) }
    single { LocationsApi(get(), get()) }
    single { DocumentsApi(get()) }
    single { SearchApi(get()) }
    single { TicketsApi(get()) }
    single { ReceiptsApi(get(), get()) }
    single { PaymentMethodsApi(get()) }
    single { CalendarLinksApi(get()) }
    single { MetadataApi(get()) }
    single { OrgChartApi(get()) }
    single { QuidApi(get(), get()) }
    single { PodcastsApi(get()) }
    single { LocalOfficesApi(get()) }
    single { ExAppsApi(get(), get()) }
    single { PasskeyApi(get()) }
    single { WrapApi(get()) }

    // i18n
    single { TranslationLoader(get(), get(), get(), get()) }
    single { I18n(get()) }
    single { FeatureFlags(get(), get()) }

    // Realtime SSE client
    single { RealtimeClient(get(), get()) }

    // Offline-first repositories
    single { NotificationsRepository(get(), get(), get(), get()) }
    single { AddonsRepository(get(), get(), get()) }
    single { LocationsRepository(get(), get(), get()) }
    single { SearchRepository(get()) }
    single { DocumentsRepository(get(), get()) }
    single { DevicesRepository(get(), get()) }
    single { TicketsRepository(get(), get(), get(), get()) }
    single { ReceiptsRepository(get(), get(), get(), get()) }
    single { CalendarLinksRepository(get(), get(), get()) }
    single { PaymentMethodsRepository(get(), get()) }
    single { MetadataRepository(get()) }
    single { OrgChartRepository(get(), get()) }
    single { MedalsRepository(get(), get(), get(), get()) }
    single { MedalsHistoryRepository(get(), get(), get(), get()) }
    single { RegionMedalsRepository(get(), get(), get(), get(), get(), get()) }
    single { LeaderboardRepository(get(), get(), get(), get(), get(), get()) }
    single { LocalGroupRepository(get(), get(), get(), get(), get(), get(), get(), get(), get()) }
    single { QuidRepository(get(), get()) }
    single { PodcastsRepository(get()) }
    single { LocalOfficesRepository(get()) }
    single { ExAppsRepository(get(), get()) }
    single { WrapRepository(get()) }

    // Passkey: HTTP + orchestrazione, piu` il gate che decide se proporre
    // l'attivazione dopo un accesso con password.
    single { PasskeyRepository(get(), get(), get()) }
    single { PasskeyEnrollmentGate(get(), get(), get(), get()) }

    // Onboarding gate
    single { OnboardingState(get()) }
    single { Changelog(get(), get()) }
    single { DeveloperMessage(get(), get()) }
    single { BirthdayGreeting(get(), get(), get()) }

    // Public IQ test scraper (dedicated Ktor client with cookie storage)
    single { MensaTestClient() }
}
