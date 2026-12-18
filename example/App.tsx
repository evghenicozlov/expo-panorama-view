import { ExpoPanoramaView, type ExpoPanoramaViewRef } from 'expo-panorama-view';
import { useRef } from 'react';
import { Button, Platform, View } from 'react-native';

const url =
  'https://upload.wikimedia.org/wikipedia/commons/b/bd/Paros_New_Golden_Beach_North_Panosphere_20250830.jpg?utm_source=commons.wikimedia.org&utm_campaign=imageinfo&utm_content=original';

export default function App() {
  const panoramaRef = useRef<ExpoPanoramaViewRef>(null);
  return (
    <View style={styles.view}>
      <ExpoPanoramaView
        ref={panoramaRef}
        style={styles.view}
        source={{ uri: url, headers: { 'User-Agent': 'Viewrama/1.0 (https://eclabs.com)' } }}
        enableMotion
        useInitialTilt
        onTap={() => console.log('Tapped!')}
      />
      {Platform.OS !== 'web' && (
        <View style={{ padding: 16, paddingBottom: 32 }}>
          <Button
            title="Reset position"
            onPress={() => {
              panoramaRef.current?.reset().catch(console.warn);
            }}
          />
        </View>
      )}
    </View>
  );
}

const styles = {
  view: { flex: 1 },
};
